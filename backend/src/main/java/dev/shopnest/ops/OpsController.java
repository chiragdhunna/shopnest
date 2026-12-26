package dev.shopnest.ops;

import dev.shopnest.auth.Sessions;
import dev.shopnest.auth.Staff;
import dev.shopnest.common.ApiException;
import dev.shopnest.common.Audit;
import dev.shopnest.common.Money;
import dev.shopnest.common.Tx;
import dev.shopnest.refund.PolicyRegistry;
import dev.shopnest.refund.PolicyTerms;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** The stop switch, two-person policy releases, the review queue and the audit log. */
@RestController
@Profile("api")
class OpsController {
  private final JdbcClient db;
  private final Tx tx;
  private final Sessions sessions;
  private final PolicyRegistry policies;
  private final Audit audit;

  OpsController(JdbcClient db, Tx tx, Sessions sessions, PolicyRegistry policies, Audit audit) {
    this.db = db;
    this.tx = tx;
    this.sessions = sessions;
    this.policies = policies;
    this.audit = audit;
  }

  record Code(String code) {}

  record Status(boolean paymentsOn, long epoch, boolean resumeRequested, boolean requestedByYou, Long auditBreak) {}

  record Bundle(
      String version, String state, long directPaise, long capPaise, long twoVotePaise, int returnDays, String draftedBy,
      String approvedBy, OffsetDateTime createdAt) {}

  record Draft(String version, String direct, String cap, Integer returnDays) {}

  record QueueRow(
      String id, String refundId, String state, long amountPaise, String routeReason, int requiredVotes, String assignees,
      OffsetDateTime expiresAt) {}

  record AuditRow(long seq, OffsetDateTime at, String actor, String action, String decision, String subject, String detail, String hash) {}

  private record Control(boolean paymentsOn, long epoch, Long resumeRequestedBy) {}

  @GetMapping("/api/staff/ops/status")
  Status status(@AuthenticationPrincipal Staff staff) {
    Control control = db.sql("SELECT payments_on, epoch, resume_requested_by FROM control").query(Control.class).single();
    Long broken = (Long) db.sql("SELECT audit_first_break() AS seq").query().singleRow().get("seq");
    return new Status(control.paymentsOn(), control.epoch(), control.resumeRequestedBy() != null,
        control.resumeRequestedBy() != null && control.resumeRequestedBy() == staff.id(), broken);
  }

  /** One person can stop payments. Taking the row lock waits out any send being claimed right now. */
  @PostMapping("/api/staff/ops/stop")
  void stop(@AuthenticationPrincipal Staff staff) {
    tx.run(() -> {
      lockControl();
      db.sql("UPDATE control SET payments_on = FALSE, resume_requested_by = NULL, changed_by = ?, changed_at = now()")
          .param(staff.id()).update();
      audit.append(staff.actor(), "stop_payments", "STOPPED", null, Map.of());
      return null;
    });
  }

  /** Two different people are needed to start again. */
  @PostMapping("/api/staff/ops/resume")
  void resume(@AuthenticationPrincipal Staff staff, @RequestBody Code body) {
    sessions.stepUp(staff, "RESUME", String.valueOf(body.code()));
    tx.run(() -> {
      Control control = lockControl();
      if (control.paymentsOn()) {
        return null;
      }
      if (control.resumeRequestedBy() == null) {
        db.sql("UPDATE control SET resume_requested_by = ?").param(staff.id()).update();
        audit.append(staff.actor(), "resume_payments", "REQUESTED", null, Map.of());
        return null;
      }
      if (control.resumeRequestedBy() == staff.id()) {
        throw ApiException.conflict("SECOND_PERSON", "Someone else has to approve the restart");
      }
      db.sql("UPDATE control SET payments_on = TRUE, resume_requested_by = NULL, changed_by = ?, changed_at = now()")
          .param(staff.id()).update();
      audit.append(staff.actor(), "resume_payments", "RESUMED", null, Map.of("requested_by", control.resumeRequestedBy()));
      return null;
    });
  }

  private Control lockControl() {
    return db.sql("SELECT payments_on, epoch, resume_requested_by FROM control WHERE id = 1 FOR UPDATE").query(Control.class).single();
  }

  @GetMapping("/api/staff/ops/policies")
  List<Bundle> bundles() {
    return db.sql("SELECT b.version, b.state, b.direct_paise, b.cap_paise, b.two_vote_paise, b.return_days, d.name AS drafted_by,"
            + " a.name AS approved_by, b.created_at FROM policy_bundle b LEFT JOIN staff d ON d.id = b.drafted_by"
            + " LEFT JOIN staff a ON a.id = b.approved_by ORDER BY b.created_at DESC")
        .query(Bundle.class).list();
  }

  /** Drafts new limits. The reviewed wording is carried over from the active release. */
  @PostMapping("/api/staff/ops/policies")
  void draft(@AuthenticationPrincipal Staff staff, @RequestBody Draft body) {
    if (body.version() == null || !body.version().matches("v[0-9]{1,3}\\.[0-9]{1,3}") || body.returnDays() == null
        || body.returnDays() < 1 || body.returnDays() > 365) {
      throw ApiException.badRequest("INVALID_DRAFT", "Use a version like v3.0 and 1 to 365 return days");
    }
    long direct = Money.parseRupees(body.direct());
    long cap = Money.parseRupees(body.cap());
    if (direct > cap) {
      throw ApiException.badRequest("INVALID_DRAFT", "The single-refund limit can't be above the daily cap");
    }
    tx.run(() -> {
      PolicyTerms active = policies.active();
      int added = db.sql("INSERT INTO policy_bundle (version, state, direct_paise, cap_paise, two_vote_paise, window_seconds,"
              + " return_days, drafted_by) VALUES (?, 'DRAFT', ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING")
          .params(body.version(), direct, cap, active.twoVotePaise(), active.windowSeconds(), body.returnDays(), staff.id()).update();
      if (added == 0) {
        throw ApiException.conflict("VERSION_EXISTS", "That version already exists");
      }
      db.sql("INSERT INTO policy_section (bundle_version, topic, locale, section_ref, title, excerpt)"
              + " SELECT ?, topic, locale, section_ref, title, excerpt FROM policy_section WHERE bundle_version = ?")
          .params(body.version(), active.version()).update();
      audit.append(staff.actor(), "draft_policy", "DRAFT", body.version(), Map.of("direct", direct, "cap", cap));
      return null;
    });
  }

  /** A second person signs. The new epoch makes every unsent refund and open quote stale. */
  @PostMapping("/api/staff/ops/policies/{version}/approve")
  void approve(@AuthenticationPrincipal Staff staff, @PathVariable String version, @RequestBody Code body) {
    sessions.stepUp(staff, "POLICY", String.valueOf(body.code()));
    tx.run(() -> {
      lockControl();
      Long drafter = db.sql("SELECT drafted_by FROM policy_bundle WHERE version = ? AND state = 'DRAFT' FOR UPDATE").param(version)
          .query(Long.class).optional().orElseThrow(ApiException::notFound);
      if (drafter == staff.id()) {
        throw ApiException.conflict("SECOND_PERSON", "Someone else has to approve your draft");
      }
      db.sql("UPDATE policy_bundle SET state = 'RETIRED' WHERE state = 'ACTIVE'").update();
      db.sql("UPDATE policy_bundle SET state = 'ACTIVE', approved_by = ?, activated_at = now(), signature = ? WHERE version = ?")
          .params(staff.id(), policies.sign(policies.find(version)), version).update();
      db.sql("UPDATE control SET epoch = epoch + 1, changed_by = ?, changed_at = now()").param(staff.id()).update();
      audit.append(staff.actor(), "publish_policy", "ACTIVE", version, Map.of("drafted_by", drafter));
      return null;
    });
  }

  @GetMapping("/api/staff/ops/queue")
  List<QueueRow> queue() {
    return db.sql("SELECT t.id, t.refund_id, t.state, r.amount_paise, r.route_reason, t.required_votes, t.expires_at,"
            + " (SELECT string_agg(s.name, ', ' ORDER BY s.name) FROM ticket_assignee a JOIN staff s ON s.id = a.staff_id"
            + " WHERE a.ticket_id = t.id) AS assignees FROM ticket t JOIN refund r ON r.id = t.refund_id"
            + " ORDER BY t.state IN ('PENDING', 'PART_VOTED') DESC, t.created_at DESC LIMIT 100")
        .query(QueueRow.class).list();
  }

  @GetMapping("/api/staff/ops/audit")
  List<AuditRow> auditLog() {
    return db.sql("SELECT seq, at, actor, action, decision, subject, detail, hash FROM audit_event ORDER BY seq DESC LIMIT 200")
        .query(AuditRow.class).list();
  }
}
