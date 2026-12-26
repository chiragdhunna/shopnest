package dev.shopnest.worker;

import dev.shopnest.common.Audit;
import dev.shopnest.common.Tx;
import dev.shopnest.refund.PolicyRegistry;
import dev.shopnest.refund.PolicyTerms;
import dev.shopnest.refund.RefundLedger;
import dev.shopnest.refund.RefundLedger.Line;
import dev.shopnest.refund.RefundLedger.Locked;
import dev.shopnest.refund.RefundLedger.Refund;
import dev.shopnest.refund.RefundState;
import dev.shopnest.worker.RefundGateway.ProviderRefund;
import dev.shopnest.worker.RefundGateway.Uncertain;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Sends each approved refund at most once, then works out what happened.
 *
 * <p>SENDING is committed before the call. If the reply is lost, or this process dies on either side
 * of the call, the refund is never sent again: it is only ever looked up.
 */
@Component
@Profile("worker")
public class PaymentWorker {
  private static final Logger log = LoggerFactory.getLogger(PaymentWorker.class);
  private static final int INQUIRIES_BEFORE_FINANCE = 5;

  private final JdbcClient db;
  private final Tx tx;
  private final RefundLedger ledger;
  private final PolicyRegistry policies;
  private final RefundGateway gateway;
  private final Audit audit;
  private final int leaseSeconds;
  private final int inquiryBaseSeconds;

  public PaymentWorker(
      JdbcClient db, Tx tx, RefundLedger ledger, PolicyRegistry policies, RefundGateway gateway, Audit audit,
      @Value("${shopnest.worker-lease-seconds}") int leaseSeconds,
      @Value("${shopnest.worker-inquiry-base-seconds}") int inquiryBaseSeconds) {
    this.db = db;
    this.tx = tx;
    this.ledger = ledger;
    this.policies = policies;
    this.gateway = gateway;
    this.audit = audit;
    this.leaseSeconds = leaseSeconds;
    this.inquiryBaseSeconds = inquiryBaseSeconds;
  }

  private record Work(String id, long customerId, String orderId) {}

  /** Sends everything that is ready. */
  public void dispatch() {
    for (Work work : find("state = 'READY'")) {
      try {
        dispatch(work);
      } catch (RuntimeException e) {
        log.error("dispatch {} failed: {}", work.id(), e.getClass().getSimpleName());
        log.debug("Details", e);
      }
    }
  }

  private void dispatch(Work work) {
    Optional<Refund> claimed = tx.run(() -> claim(work));
    if (claimed.isEmpty()) {
      return;
    }
    Refund refund = claimed.get();
    // No database lock is held while waiting for the provider.
    try {
      apply(work, gateway.send(refund.id(), refund.paymentId(), refund.amountPaise()), "send");
    } catch (Uncertain e) {
      markUnknown(work, e.getMessage());
    }
  }

  /** The send boundary: recheck everything, then commit SENDING. Only the winner may call out. */
  private Optional<Refund> claim(Work work) {
    Locked locked = ledger.lock(work.customerId(), work.orderId()).orElseThrow();
    Refund refund = ledger.lockRefund(work.id()).orElseThrow();
    if (refund.state() != RefundState.READY || !locked.control().paymentsOn()) {
      return Optional.empty();
    }
    String blocker = blocker(locked, refund);
    if (blocker != null) {
      ledger.cancelUnsent(refund, "INVALIDATED", blocker);
      audit.append("worker", "dispatch_refund", "CANCELLED", refund.id(), Map.of("why", blocker));
      return Optional.empty();
    }
    if (refund.route().equals("REVIEW")) {
      db.sql("UPDATE ticket SET state = 'CONSUMED' WHERE refund_id = ?").param(refund.id()).update();
    }
    db.sql("UPDATE refund SET state = 'SENDING', sending_at = ? WHERE id = ?").params(locked.now(), refund.id()).update();
    audit.append("worker", "dispatch_refund", "SENDING", refund.id(),
        Map.of("paise", refund.amountPaise(), "payment", refund.paymentId(), "digest", refund.digest()));
    return Optional.of(refund);
  }

  private String blocker(Locked locked, Refund refund) {
    if (locked.order().disputeOpen()) {
      return "DISPUTED";
    }
    if (refund.policyEpoch() != locked.control().epoch()) {
      return "POLICY_CHANGED";
    }
    if (!ledger.stillEligible(refund, locked)) {
      return "NOT_ELIGIBLE";
    }
    if (refund.route().equals("AUTO")) {
      PolicyTerms terms = policies.active();
      long others = ledger.exposure(refund.customerId(), locked.now(), terms.windowSeconds(), refund.id());
      boolean debited = db.sql("SELECT count(*) FROM auto_debit WHERE refund_id = ? AND amount_paise = ?")
          .params(refund.id(), refund.amountPaise()).query(Integer.class).single() == 1;
      boolean within = refund.amountPaise() <= terms.directPaise() && others + refund.amountPaise() <= terms.capPaise();
      return debited && within ? null : "LIMIT_EXCEEDED";
    }
    // The approval must still be live, for these exact terms, from people who still hold the role.
    boolean approved =
        db.sql("""
            SELECT count(*) FROM ticket t WHERE t.refund_id = ? AND t.state = 'APPROVED' AND t.digest = ?
               AND t.expires_at > ? AND t.required_votes <=
                 (SELECT count(*) FROM vote v JOIN staff s ON s.id = v.staff_id
                   WHERE v.ticket_id = t.id AND v.decision = 'APPROVE' AND s.active AND s.role = 'APPROVER')
            """)
            .params(refund.id(), refund.digest(), locked.now()).query(Integer.class).single() == 1;
    return approved ? null : "APPROVAL_NOT_VALID";
  }

  /** Looks up every refund whose outcome is not proven yet. Never sends. */
  public void reconcile() {
    // A verified webhook only tells us to look now. The provider's own record decides.
    tx.run(() -> {
      List<String> refs =
          db.sql("UPDATE provider_event SET processed_at = now(), outcome = 'INQUIRED' WHERE processed_at IS NULL"
              + " RETURNING merchant_ref").query(String.class).list();
      for (String ref : refs) {
        db.sql("UPDATE refund SET next_inquiry_at = now() WHERE id = ? AND state IN ('UNKNOWN', 'PENDING_PROVIDER')")
            .param(ref).update();
      }
      return null;
    });
    String due = "(state = 'SENDING' AND sending_at < now() - make_interval(secs => " + leaseSeconds + "))"
        + " OR (state IN ('UNKNOWN', 'PENDING_PROVIDER') AND next_inquiry_at <= now())";
    for (Work work : find(due)) {
      try {
        Optional<ProviderRefund> found = gateway.inquire(work.id());
        if (found.isPresent()) {
          apply(work, found.get(), "inquiry");
        } else {
          markUnknown(work, "no provider record");
        }
      } catch (Uncertain e) {
        markUnknown(work, e.getMessage());
      } catch (RuntimeException e) {
        log.error("reconcile {} failed: {}", work.id(), e.getClass().getSimpleName());
        log.debug("Details", e);
      }
    }
  }

  private List<Work> find(String condition) {
    return db.sql("SELECT id, customer_id, order_id FROM refund WHERE " + condition + " ORDER BY created_at LIMIT 20")
        .query(Work.class).list();
  }

  /** Applies a provider record once, and only if it is about exactly the refund we asked for. */
  private void apply(Work work, ProviderRefund reply, String source) {
    tx.run(() -> {
      ledger.lock(work.customerId(), work.orderId()).orElseThrow();
      Refund refund = ledger.lockRefund(work.id()).orElseThrow();
      if (!refund.state().live() || refund.state().unsent()) {
        return null;
      }
      boolean matches =
          refund.id().equals(reply.merchantRef()) && refund.paymentId().equals(reply.paymentId())
              && refund.amountPaise() == reply.amountPaise() && "INR".equals(reply.currency()) && reply.id() != null;
      if (!matches) {
        hold(refund, "provider record does not match");
        openFinanceCase(refund, "Provider record does not match the request");
        audit.append("worker", "refund_outcome", "MISMATCH", refund.id(), Map.of("source", source));
        return null;
      }
      switch (String.valueOf(reply.state())) {
        case "SUCCESS" -> {
          for (Line line : ledger.lines(refund.id())) {
            if (line.unitId() != null) {
              db.sql("UPDATE order_unit SET held_paise = held_paise - ?, refunded_paise = refunded_paise + ? WHERE id = ?")
                  .params(line.amountPaise(), line.amountPaise(), line.unitId()).update();
            }
          }
          db.sql("UPDATE capture SET held_paise = held_paise - ?, refunded_paise = refunded_paise + ? WHERE payment_id = ?")
              .params(refund.amountPaise(), refund.amountPaise(), refund.paymentId()).update();
          finish(refund, "SUCCESS", reply.id());
        }
        case "FAILED" -> {
          for (Line line : ledger.lines(refund.id())) {
            if (line.unitId() != null) {
              db.sql("UPDATE order_unit SET held_paise = held_paise - ? WHERE id = ?")
                  .params(line.amountPaise(), line.unitId()).update();
            }
          }
          db.sql("UPDATE capture SET held_paise = held_paise - ? WHERE payment_id = ?")
              .params(refund.amountPaise(), refund.paymentId()).update();
          finish(refund, "FAILED_FINAL", reply.id());
        }
        case "PENDING" -> {
          db.sql("UPDATE refund SET state = 'PENDING_PROVIDER', provider_ref = ?, inquiries = inquiries + 1,"
                  + " next_inquiry_at = now() + make_interval(secs => ?) WHERE id = ?")
              .params(reply.id(), backoff(refund.inquiries()), refund.id()).update();
          if (refund.state() == RefundState.PENDING_PROVIDER) {
            return null;
          }
        }
        default -> {
          hold(refund, "unrecognised provider state");
          return null;
        }
      }
      audit.append("worker", "refund_outcome", reply.state(), refund.id(),
          Map.of("source", source, "provider_ref", reply.id(), "paise", refund.amountPaise()));
      return null;
    });
  }

  private void finish(Refund refund, String state, String providerRef) {
    db.sql("UPDATE refund SET state = ?, provider_ref = ?, next_inquiry_at = NULL WHERE id = ?")
        .params(state, providerRef, refund.id()).update();
  }

  private void markUnknown(Work work, String why) {
    tx.run(() -> {
      ledger.lock(work.customerId(), work.orderId()).orElseThrow();
      Refund refund = ledger.lockRefund(work.id()).orElseThrow();
      if (refund.state().live() && !refund.state().unsent()) {
        hold(refund, why);
        if (refund.inquiries() + 1 == INQUIRIES_BEFORE_FINANCE) {
          openFinanceCase(refund, "Provider cannot confirm the outcome");
        }
        if (refund.state() == RefundState.SENDING) {
          audit.append("worker", "refund_outcome", "UNKNOWN", refund.id(), Map.of("why", why));
        }
      }
      return null;
    });
  }

  /** Not knowing keeps the hold. There is no timer that gives the money back. */
  private void hold(Refund refund, String why) {
    db.sql("UPDATE refund SET state = 'UNKNOWN', inquiries = inquiries + 1,"
            + " next_inquiry_at = now() + make_interval(secs => ?) WHERE id = ?")
        .params(backoff(refund.inquiries()), refund.id()).update();
    log.warn("refund {} outcome unknown: {}", refund.id(), why);
  }

  private int backoff(int inquiries) {
    return (int) Math.min(3600, inquiryBaseSeconds * (1L << Math.min(inquiries, 12)));
  }

  private void openFinanceCase(Refund refund, String summary) {
    db.sql("INSERT INTO support_case (id, customer_id, kind, order_id, refund_id, summary)"
            + " VALUES ('C' || nextval('case_number'), ?, 'FINANCE', ?, ?, ?) ON CONFLICT DO NOTHING")
        .params(refund.customerId(), refund.orderId(), refund.id(), summary).update();
  }
}
