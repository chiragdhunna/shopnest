package dev.shopnest.refund;

import dev.shopnest.TestDatabase;
import dev.shopnest.auth.Customer;
import dev.shopnest.auth.Sessions;
import dev.shopnest.auth.Staff;
import dev.shopnest.auth.Totp;
import dev.shopnest.migrate.DemoData;
import dev.shopnest.refund.RefundService.Offered;
import dev.shopnest.refund.RefundService.Quote;
import dev.shopnest.refund.RefundViews.RefundView;
import dev.shopnest.worker.PaymentWorker;
import dev.shopnest.worker.RefundGateway;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The api and the worker wired to a test database and a scriptable provider. */
class Shop {
  final TestDatabase base;
  final RefundViews views;
  final RefundService refunds;
  final ApprovalService approvals;
  final Provider provider = new Provider();
  final PaymentWorker worker;

  Shop() throws Exception {
    base = TestDatabase.create();
    TestDatabase.Role api = base.api;
    views = new RefundViews(api.db);
    refunds = new RefundService(api.db, api.tx, api.ledger, api.policies, views, api.audit);
    approvals = new ApprovalService(api.db, api.tx, api.ledger, new Sessions(api.db), api.audit);
    worker = newWorker();
  }

  PaymentWorker newWorker() {
    TestDatabase.Role w = base.worker;
    return new PaymentWorker(w.db, w.tx, w.ledger, w.policies, provider, w.audit, 0, 0);
  }

  Quote quote(Customer customer, String order, Reason reason, int... items) {
    List<Long> units = Arrays.stream(items).mapToObj(i -> base.unit(order, i)).toList();
    RefundService.QuoteResult result = refunds.quote(customer, order, units, reason, null);
    if (result instanceof Offered offered) {
      return offered.quote();
    }
    throw new AssertionError("no quote: " + result);
  }

  RefundView confirm(Customer customer, Quote quote) {
    return refunds.confirm(customer, quote.quoteId(), quote.nonce(), quote.idempotencyKey());
  }

  RefundState state(String refundId) {
    return RefundState.valueOf(base.owner.db.sql("SELECT state FROM refund WHERE id = ?").param(refundId).query(String.class).single());
  }

  long number(String sql, Object... params) {
    return base.owner.db.sql(sql).params(params).query(Long.class).single();
  }

  /** Votes as each assigned approver in turn. */
  void decide(String ticketId, boolean... approvals) {
    List<Long> assigned = base.owner.db.sql("SELECT staff_id FROM ticket_assignee WHERE ticket_id = ? ORDER BY staff_id").param(ticketId)
        .query(Long.class).list();
    for (int i = 0; i < approvals.length; i++) {
      vote(assigned.get(i), ticketId, approvals[i]);
    }
  }

  void vote(long staffId, String ticketId, boolean approve) {
    record T(int version, String digest) {}
    T ticket = base.owner.db.sql("SELECT version, digest FROM ticket WHERE id = ?").param(ticketId)
        .query((rs, i) -> new T(rs.getInt(1), rs.getString(2))).single();
    approvals.vote(staff(staffId), ticketId, approve, ticket.version(), ticket.digest(), freshCode(staffId));
  }

  Staff staff(long id) {
    return new Staff(id, "Test", "APPROVER", "hash", "csrf");
  }

  /** Forgets earlier use of the current code, so tests don't have to wait 30 seconds between votes. */
  String freshCode(long staffId) {
    base.owner.db.sql("DELETE FROM totp_use WHERE staff_id = ?").param(staffId).update();
    String username = base.owner.db.sql("SELECT username FROM staff WHERE id = ?").param(staffId).query(String.class).single();
    return Totp.code(DemoData.totpSecret(TestDatabase.TOTP_SEED, username), System.currentTimeMillis() / 30_000);
  }

  void assertBooksBalance() {
    long live = number("SELECT count(*) FROM capture c WHERE c.held_paise <> (SELECT coalesce(sum(amount_paise), 0) FROM refund r"
        + " WHERE r.payment_id = c.payment_id AND r.state IN ('AWAIT_REVIEW','READY','SENDING','PENDING_PROVIDER','UNKNOWN'))");
    long done = number("SELECT count(*) FROM capture c WHERE c.refunded_paise <> (SELECT coalesce(sum(amount_paise), 0) FROM refund r"
        + " WHERE r.payment_id = c.payment_id AND r.state = 'SUCCESS')");
    long units = number("SELECT count(*) FROM order_unit u WHERE u.refunded_paise <> (SELECT coalesce(sum(l.amount_paise), 0)"
        + " FROM refund_line l JOIN refund r ON r.id = l.refund_id WHERE l.unit_id = u.id AND r.state = 'SUCCESS')");
    if (live + done + units != 0) {
      throw new AssertionError("ledger does not balance: " + live + " " + done + " " + units);
    }
  }

  /** What the provider does with the next send. The provider's own books are {@link #records}. */
  enum Mode { NORMAL, LOST_REPLY, LOST_REQUEST, PENDING, FAIL, WRONG_AMOUNT }

  static class Provider implements RefundGateway {
    volatile Mode mode = Mode.NORMAL;
    final Map<String, ProviderRefund> records = new HashMap<>();
    final List<String> sends = new ArrayList<>();

    @Override
    public synchronized ProviderRefund send(String ref, String payment, long paise) throws Uncertain {
      sends.add(ref);
      if (mode == Mode.LOST_REQUEST) {
        throw new Uncertain("timeout");
      }
      String state = switch (mode) {
        case PENDING -> "PENDING";
        case FAIL -> "FAILED";
        default -> "SUCCESS";
      };
      long amount = mode == Mode.WRONG_AMOUNT ? paise + 1 : paise;
      records.putIfAbsent(ref, new ProviderRefund("rfnd_" + ref, ref, payment, amount, "INR", state));
      if (mode == Mode.LOST_REPLY) {
        throw new Uncertain("timeout");
      }
      return records.get(ref);
    }

    @Override
    public synchronized Optional<ProviderRefund> inquire(String ref) {
      return Optional.ofNullable(records.get(ref));
    }

    synchronized void settle(String ref, String state) {
      ProviderRefund r = records.get(ref);
      records.put(ref, new ProviderRefund(r.id(), ref, r.paymentId(), r.amountPaise(), "INR", state));
    }
  }
}
