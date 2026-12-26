package dev.shopnest.refund;

import dev.shopnest.refund.Eligibility.OrderFacts;
import dev.shopnest.refund.Eligibility.ReturnCase;
import dev.shopnest.refund.Eligibility.UnitFacts;
import dev.shopnest.refund.Eligibility.Verdict;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The locked view of one customer's order that every money decision is made from.
 *
 * <p>Lock order is always control, customer, order, capture, units, refund, ticket. Locking the
 * customer row (not just the order) is what makes two orders share one 24 hour cap.
 */
@Component
@Profile("api | worker")
public class RefundLedger {
  private final JdbcClient db;
  private final PolicyRegistry policies;

  public RefundLedger(JdbcClient db, PolicyRegistry policies) {
    this.db = db;
    this.policies = policies;
  }

  public record Control(boolean paymentsOn, long epoch) {}

  public record Capture(String paymentId, long amountPaise, long refundedPaise, long heldPaise) {
    public long availablePaise() {
      return amountPaise - refundedPaise - heldPaise;
    }
  }

  public record Line(Long unitId, long amountPaise) {}

  public record Refund(
      String id, String quoteId, long customerId, String orderId, String paymentId, Reason reason, long amountPaise,
      String route, RefundState state, String idempotencyKey, String digest, long policyEpoch, String providerRef,
      OffsetDateTime createdAt, int inquiries) {}

  public record Locked(
      Control control, OrderFacts order, Capture capture, List<UnitFacts> units, List<ReturnCase> cases, OffsetDateTime now) {

    public UnitFacts unit(long id) {
      return units.stream().filter(u -> u.id() == id).findFirst().orElse(null);
    }

    public Verdict verdict(UnitFacts unit, Reason reason, int returnDays, OffsetDateTime filedAt) {
      ReturnCase evidence =
          cases.stream().filter(c -> c.unitId() == unit.id() && c.reason() == reason).findFirst().orElse(null);
      return Eligibility.check(order, unit, reason, evidence, returnDays, filedAt);
    }
  }

  /** Must run inside a transaction. Empty when the order is missing, unpaid or someone else's. */
  public Optional<Locked> lock(long customerId, String orderId) {
    Control control = db.sql("SELECT payments_on, epoch FROM control WHERE id = 1 FOR SHARE").query(Control.class).single();
    db.sql("SELECT id FROM customer WHERE id = ? FOR UPDATE").param(customerId).query(Long.class).single();
    Optional<OrderFacts> order =
        db.sql("SELECT id, customer_id, status, dispute_open, delivered_at FROM orders WHERE id = ? AND customer_id = ? FOR UPDATE")
            .params(orderId, customerId).query(OrderFacts.class).optional();
    if (order.isEmpty()) {
      return Optional.empty();
    }
    Optional<Capture> capture =
        db.sql("SELECT payment_id, amount_paise, refunded_paise, held_paise FROM capture WHERE order_id = ? FOR UPDATE")
            .param(orderId).query(Capture.class).optional();
    if (capture.isEmpty()) {
      return Optional.empty();
    }
    List<UnitFacts> units =
        db.sql("SELECT id, title, sku_class, net_paise, refunded_paise, held_paise, activated_at"
                + " FROM order_unit WHERE order_id = ? ORDER BY id FOR UPDATE")
            .param(orderId).query(UnitFacts.class).list();
    List<ReturnCase> cases =
        db.sql("SELECT unit_id, reason, state, opened_at FROM return_case WHERE order_id = ?")
            .param(orderId).query(ReturnCase.class).list();
    // Read the clock after waiting for locks, so a queued request is judged at the right moment.
    OffsetDateTime now = db.sql("SELECT clock_timestamp()").query(OffsetDateTime.class).single();
    return Optional.of(new Locked(control, order.get(), capture.get(), units, cases, now));
  }

  /**
   * Automatic refunds that count against the cap: everything authorised in the window, plus older
   * ones whose outcome is still open. A refund cancelled before sending never moved money.
   */
  public long exposure(long customerId, OffsetDateTime now, int windowSeconds, String exceptRefundId) {
    return db.sql(
            """
            SELECT coalesce(sum(d.amount_paise), 0) FROM auto_debit d JOIN refund r ON r.id = d.refund_id
             WHERE d.customer_id = ? AND d.refund_id <> ? AND r.state <> 'CANCELLED'
               AND (d.authorized_at > ?::timestamptz - make_interval(secs => ?)
                    OR r.state NOT IN ('SUCCESS', 'FAILED_FINAL'))
            """)
        .params(customerId, exceptRefundId, now, windowSeconds)
        .query(Long.class)
        .single();
  }

  public Optional<Refund> lockRefund(String refundId) {
    return db.sql("SELECT * FROM refund WHERE id = ? FOR UPDATE").param(refundId).query(Refund.class).optional();
  }

  public List<Line> lines(String refundId) {
    return db.sql("SELECT unit_id, amount_paise FROM refund_line WHERE refund_id = ? ORDER BY unit_id")
        .param(refundId).query(Line.class).list();
  }

  /** True when every line is still allowed by policy and evidence. Balances are held separately. */
  public boolean stillEligible(Refund refund, Locked locked) {
    PolicyTerms terms = policies.active();
    return lines(refund.id()).stream()
        .filter(line -> line.unitId() != null)
        .allMatch(line -> locked.verdict(locked.unit(line.unitId()), refund.reason(), terms.returnDays(), refund.createdAt())
            == Verdict.ELIGIBLE);
  }

  /** Cancels a refund that was provably never sent and gives its hold back. */
  public void cancelUnsent(Refund refund, String ticketState, String closeReason) {
    if (!refund.state().unsent()) {
      throw new IllegalStateException("refund " + refund.id() + " may already have been sent");
    }
    for (Line line : lines(refund.id())) {
      if (line.unitId() != null) {
        db.sql("UPDATE order_unit SET held_paise = held_paise - ? WHERE id = ?")
            .params(line.amountPaise(), line.unitId()).update();
      }
    }
    db.sql("UPDATE capture SET held_paise = held_paise - ? WHERE payment_id = ?")
        .params(refund.amountPaise(), refund.paymentId()).update();
    db.sql("UPDATE refund SET state = 'CANCELLED', close_reason = ? WHERE id = ?")
        .params(closeReason, refund.id()).update();
    db.sql("UPDATE ticket SET state = ? WHERE refund_id = ? AND state IN ('PENDING', 'PART_VOTED', 'APPROVED')")
        .params(ticketState, refund.id()).update();
  }
}
