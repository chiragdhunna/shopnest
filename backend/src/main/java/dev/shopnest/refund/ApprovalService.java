package dev.shopnest.refund;

import dev.shopnest.auth.Sessions;
import dev.shopnest.auth.Staff;
import dev.shopnest.common.ApiException;
import dev.shopnest.common.Audit;
import dev.shopnest.common.Tx;
import dev.shopnest.refund.RefundLedger.Locked;
import dev.shopnest.refund.RefundLedger.Refund;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** The human decision path. Nothing in the chat package calls it. */
@Service
@Profile("api")
public class ApprovalService {
  private final JdbcClient db;
  private final Tx tx;
  private final RefundLedger ledger;
  private final Sessions sessions;
  private final Audit audit;

  public ApprovalService(JdbcClient db, Tx tx, RefundLedger ledger, Sessions sessions, Audit audit) {
    this.db = db;
    this.tx = tx;
    this.ledger = ledger;
    this.sessions = sessions;
    this.audit = audit;
  }

  /** Facts only: no customer name, contact details, or anything the customer typed. */
  public record TicketView(
      String id, String state, int version, String digest, int requiredVotes, int approvals, boolean voted,
      String refundId, String orderId, long amountPaise, long paidPaise, Reason reason, String routeReason, String items,
      OffsetDateTime createdAt, OffsetDateTime expiresAt) {}

  public List<TicketView> assignedTo(Staff staff) {
    return db.sql(
            """
            SELECT t.id, t.state, t.version, t.digest, t.required_votes,
                   (SELECT count(*) FROM vote v WHERE v.ticket_id = t.id AND v.decision = 'APPROVE') AS approvals,
                   EXISTS (SELECT 1 FROM vote v WHERE v.ticket_id = t.id AND v.staff_id = a.staff_id) AS voted,
                   r.id AS refund_id, r.order_id, r.amount_paise, c.amount_paise AS paid_paise, r.reason, r.route_reason,
                   (SELECT string_agg(coalesce(u.title, 'Shipping'), ', ' ORDER BY u.id) FROM refund_line l
                      LEFT JOIN order_unit u ON u.id = l.unit_id WHERE l.refund_id = r.id) AS items,
                   t.created_at, t.expires_at
              FROM ticket_assignee a JOIN ticket t ON t.id = a.ticket_id JOIN refund r ON r.id = t.refund_id
              JOIN capture c ON c.payment_id = r.payment_id
             WHERE a.staff_id = ?
             ORDER BY t.state IN ('PENDING', 'PART_VOTED') DESC, t.expires_at LIMIT 100
            """)
        .param(staff.id()).query(TicketView.class).list();
  }

  private record Ticket(
      String id, String refundId, String state, int requiredVotes, String digest, int version, OffsetDateTime expiresAt) {}

  /** One assigned approver, one vote, on exactly the version and terms they were looking at. */
  public void vote(Staff staff, String ticketId, boolean approve, int version, String digest, String code) {
    sessions.stepUp(staff, "VOTE", code);
    record Owner(String refundId, long customerId, String orderId) {}
    Owner owner =
        db.sql("SELECT r.id, r.customer_id, r.order_id FROM ticket t JOIN refund r ON r.id = t.refund_id"
                + " JOIN ticket_assignee a ON a.ticket_id = t.id AND a.staff_id = ? WHERE t.id = ?")
            .params(staff.id(), ticketId)
            .query((rs, i) -> new Owner(rs.getString(1), rs.getLong(2), rs.getString(3)))
            .optional().orElseThrow(ApiException::notFound);

    String problem = tx.run(() -> {
      Locked locked = ledger.lock(owner.customerId(), owner.orderId()).orElseThrow(ApiException::notFound);
      Refund refund = ledger.lockRefund(owner.refundId()).orElseThrow(ApiException::notFound);
      Ticket ticket = db.sql("SELECT * FROM ticket WHERE id = ? FOR UPDATE").param(ticketId).query(Ticket.class).single();
      if (!List.of("PENDING", "PART_VOTED").contains(ticket.state()) || ticket.version() != version
          || !ticket.digest().equals(digest)) {
        throw ApiException.conflict("STALE_TICKET", "This ticket changed. Reload it before deciding");
      }
      boolean already = db.sql("SELECT count(*) FROM vote WHERE ticket_id = ? AND staff_id = ?")
          .params(ticketId, staff.id()).query(Integer.class).single() > 0;
      if (already) {
        throw ApiException.conflict("ALREADY_VOTED", "You already voted on this ticket");
      }
      if (approve) {
        // A vote cannot rescue a request whose facts no longer hold. Close it and say why.
        String blocker = blocker(locked, refund, ticket);
        if (blocker != null) {
          ledger.cancelUnsent(refund, blocker.equals("EXPIRED") ? "EXPIRED" : "INVALIDATED", blocker);
          audit.append(staff.actor(), "vote", "INVALIDATED", ticketId, Map.of("why", blocker, "refund", refund.id()));
          return blocker;
        }
      }
      db.sql("INSERT INTO vote (ticket_id, staff_id, decision, digest) VALUES (?, ?, ?, ?)")
          .params(ticketId, staff.id(), approve ? "APPROVE" : "REJECT", digest).update();
      String outcome;
      if (!approve) {
        ledger.cancelUnsent(refund, "REJECTED", "REJECTED");
        outcome = "REJECTED";
      } else {
        int approvals = db.sql("SELECT count(*) FROM vote WHERE ticket_id = ? AND decision = 'APPROVE'")
            .param(ticketId).query(Integer.class).single();
        outcome = approvals >= ticket.requiredVotes() ? "APPROVED" : "PART_VOTED";
        db.sql("UPDATE ticket SET state = ? WHERE id = ?").params(outcome, ticketId).update();
        if (outcome.equals("APPROVED")) {
          db.sql("UPDATE refund SET state = 'READY' WHERE id = ?").param(refund.id()).update();
        }
      }
      audit.append(staff.actor(), "vote", outcome, ticketId,
          Map.of("refund", refund.id(), "paise", refund.amountPaise(), "digest", digest));
      return null;
    });
    if (problem != null) {
      throw ApiException.conflict("TICKET_CLOSED", "This request can no longer be approved (" + problem + ")");
    }
  }

  private String blocker(Locked locked, Refund refund, Ticket ticket) {
    if (locked.now().isAfter(ticket.expiresAt())) {
      return "EXPIRED";
    }
    if (locked.order().disputeOpen()) {
      return "DISPUTED";
    }
    if (refund.policyEpoch() != locked.control().epoch()) {
      return "POLICY_CHANGED";
    }
    return ledger.stillEligible(refund, locked) ? null : "NOT_ELIGIBLE";
  }

  /** Unanswered tickets lapse after 72 hours and release their hold. */
  @Scheduled(fixedDelay = 60_000, initialDelay = 10_000)
  public void expireOldTickets() {
    record Due(String refundId, long customerId, String orderId) {}
    List<Due> due =
        db.sql("SELECT r.id, r.customer_id, r.order_id FROM ticket t JOIN refund r ON r.id = t.refund_id"
                + " WHERE t.state IN ('PENDING', 'PART_VOTED', 'APPROVED') AND t.expires_at < now() LIMIT 50")
            .query((rs, i) -> new Due(rs.getString(1), rs.getLong(2), rs.getString(3))).list();
    for (Due item : due) {
      tx.run(() -> {
        ledger.lock(item.customerId(), item.orderId());
        Refund refund = ledger.lockRefund(item.refundId()).orElseThrow();
        if (refund.state().unsent()) {
          ledger.cancelUnsent(refund, "EXPIRED", "EXPIRED");
          audit.append("system", "expire_ticket", "EXPIRED", refund.id(), Map.of());
        }
        return null;
      });
    }
  }
}
