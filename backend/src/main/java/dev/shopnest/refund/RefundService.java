package dev.shopnest.refund;

import dev.shopnest.auth.Customer;
import dev.shopnest.common.ApiException;
import dev.shopnest.common.Audit;
import dev.shopnest.common.Hashes;
import dev.shopnest.common.Tx;
import dev.shopnest.refund.Eligibility.UnitFacts;
import dev.shopnest.refund.Eligibility.Verdict;
import dev.shopnest.refund.RefundLedger.Line;
import dev.shopnest.refund.RefundLedger.Locked;
import dev.shopnest.refund.RefundLedger.Refund;
import dev.shopnest.refund.RefundViews.RefundView;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Quotes a refund, then turns one confirmed quote into at most one refund.
 *
 * <p>This is the only way to create a refund. It reserves the money and records the decision. It
 * cannot send anything: that needs a credential this process does not have.
 */
@Service
@Profile("api")
public class RefundService {
  static final int QUOTE_MINUTES = 10;
  static final int TICKET_HOURS = 72;

  private final JdbcClient db;
  private final Tx tx;
  private final RefundLedger ledger;
  private final PolicyRegistry policies;
  private final RefundViews views;
  private final Audit audit;

  public RefundService(JdbcClient db, Tx tx, RefundLedger ledger, PolicyRegistry policies, RefundViews views, Audit audit) {
    this.db = db;
    this.tx = tx;
    this.ledger = ledger;
    this.policies = policies;
    this.views = views;
    this.audit = audit;
  }

  public record QuoteLine(Long unitId, String title, long amountPaise) {}

  /** {@code nonce} is shown once, inside the confirmation card. Typed text can never supply it. */
  public record Quote(
      String quoteId, String nonce, String idempotencyKey, String orderId, Reason reason, List<QuoteLine> lines,
      long amountPaise, boolean needsReview, String policyVersion, OffsetDateTime expiresAt) {}

  public sealed interface QuoteResult {}

  public record Offered(Quote quote) implements QuoteResult {}

  /** At least one chosen item does not qualify. Never quietly refund a smaller set instead. */
  public record NotEligible(Map<Long, Verdict> verdicts) implements QuoteResult {}

  public record AlreadyActive(RefundView refund) implements QuoteResult {}

  public record NothingLeft() implements QuoteResult {}

  public record TooMuch(long maximumPaise) implements QuoteResult {}

  public QuoteResult quote(Customer customer, String orderId, List<Long> unitIds, Reason asked, Long requestedPaise) {
    return tx.run(() -> {
      Locked locked = ledger.lock(customer.id(), orderId).orElseThrow(ApiException::notFound);
      Optional<RefundView> live = liveRefund(customer.id(), orderId);
      if (live.isPresent()) {
        return new AlreadyActive(live.get());
      }
      PolicyTerms terms = policies.active();
      Reason reason = locked.order().status().equals("CANCELLED") ? Reason.CANCELLED : asked;
      List<UnitFacts> chosen = new ArrayList<>();
      for (long id : new TreeSet<>(unitIds)) {
        UnitFacts unit = locked.unit(id);
        if (unit == null) {
          throw ApiException.notFound();
        }
        chosen.add(unit);
      }
      if (chosen.isEmpty()) {
        throw ApiException.badRequest("NO_ITEMS", "Choose at least one item");
      }
      Map<Long, Verdict> blocked = new LinkedHashMap<>();
      for (UnitFacts unit : chosen) {
        Verdict verdict = locked.verdict(unit, reason, terms.returnDays(), locked.now());
        if (verdict != Verdict.ELIGIBLE) {
          blocked.put(unit.id(), verdict);
        }
      }
      if (!blocked.isEmpty()) {
        audit.append("customer:" + customer.id(), "quote_refund", "DENIED", orderId,
            Map.of("reason", reason, "verdicts", blocked.values().stream().map(Enum::name).sorted().toList()));
        return new NotEligible(blocked);
      }

      List<QuoteLine> lines = priceLines(locked, chosen, reason);
      long maximum = lines.stream().mapToLong(QuoteLine::amountPaise).sum();
      if (maximum == 0) {
        return new NothingLeft();
      }
      if (requestedPaise != null) {
        if (requestedPaise > maximum) {
          return new TooMuch(maximum);
        }
        lines = limitTo(lines, requestedPaise);
      }
      long amount = lines.stream().mapToLong(QuoteLine::amountPaise).sum();
      Routing.Decision route = route(customer.id(), locked, chosen, amount, terms);

      String quoteId = "Q" + Hashes.randomToken().substring(0, 16);
      String nonce = Hashes.randomToken();
      OffsetDateTime expires = locked.now().plusMinutes(QUOTE_MINUTES);
      db.sql("UPDATE quote SET superseded = TRUE WHERE order_id = ? AND consumed_at IS NULL AND NOT superseded")
          .param(orderId).update();
      db.sql("INSERT INTO quote (id, customer_id, order_id, reason, amount_paise, digest, policy_epoch, session_hash,"
              + " nonce_hash, created_at, expires_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
          .params(quoteId, customer.id(), orderId, reason.name(), amount,
              digest(customer.id(), locked, reason, toLines(lines), locked.control().epoch()), locked.control().epoch(),
              customer.sessionHash(), Hashes.sha256(nonce), locked.now(), expires)
          .update();
      for (QuoteLine line : lines) {
        db.sql("INSERT INTO quote_line (quote_id, unit_id, amount_paise) VALUES (?, ?, ?)")
            .params(quoteId, line.unitId(), line.amountPaise()).update();
      }
      audit.append("customer:" + customer.id(), "quote_refund", "OFFERED", orderId,
          Map.of("quote", quoteId, "paise", amount, "reason", reason, "policy", terms.version()));
      return new Offered(new Quote(quoteId, nonce, "K" + quoteId, orderId, reason, lines, amount, !route.automatic(),
          terms.version(), expires));
    });
  }

  /**
   * Consumes a confirmed quote. Replays, second devices and lost replies all land on the refund that
   * already exists.
   */
  public RefundView confirm(Customer customer, String quoteId, String nonce, String idempotencyKey) {
    if (quoteId == null || nonce == null || idempotencyKey == null || idempotencyKey.length() > 80) {
      throw ApiException.badRequest("INVALID_REQUEST", "That request was not understood");
    }
    String orderId =
        db.sql("SELECT order_id FROM quote WHERE id = ? AND customer_id = ?").params(quoteId, customer.id())
            .query(String.class).optional().orElseThrow(ApiException::notFound);
    String refundId = tx.run(() -> admit(customer, orderId, quoteId, nonce, idempotencyKey));
    return views.find(customer.id(), refundId).orElseThrow(ApiException::notFound);
  }

  private record StoredQuote(
      Reason reason, long amountPaise, String digest, long policyEpoch, String sessionHash, String nonceHash,
      OffsetDateTime createdAt, OffsetDateTime expiresAt, OffsetDateTime consumedAt, boolean superseded) {}

  private String admit(Customer customer, String orderId, String quoteId, String nonce, String key) {
    Locked locked = ledger.lock(customer.id(), orderId).orElseThrow(ApiException::notFound);

    // 1. Same key again: the same request gets the same refund, a different request is refused.
    record Prior(String id, String quoteId, long customerId) {}
    Optional<Prior> prior =
        db.sql("SELECT id, quote_id, customer_id FROM refund WHERE idempotency_key = ? OR quote_id = ?"
                + " ORDER BY quote_id = ? DESC LIMIT 1")
            .params(key, quoteId, quoteId).query((rs, i) -> new Prior(rs.getString(1), rs.getString(2), rs.getLong(3))).optional();
    if (prior.isPresent()) {
      if (prior.get().quoteId().equals(quoteId) && prior.get().customerId() == customer.id()) {
        return prior.get().id();
      }
      throw ApiException.conflict("KEY_REUSED", "That key belongs to a different request");
    }

    // 2. Consent: the nonce from the card, in the session that was shown the card, in time.
    StoredQuote quote =
        db.sql("SELECT * FROM quote WHERE id = ? FOR UPDATE").param(quoteId).query(StoredQuote.class).single();
    if (!Hashes.same(quote.nonceHash(), Hashes.sha256(nonce)) || !quote.sessionHash().equals(customer.sessionHash())) {
      throw ApiException.notFound();
    }
    Optional<RefundView> live = liveRefund(customer.id(), orderId);
    if (live.isPresent()) {
      return live.get().id();
    }
    PolicyTerms terms = policies.active();
    if (quote.superseded() || locked.now().isAfter(quote.expiresAt()) || quote.policyEpoch() != locked.control().epoch()) {
      throw ApiException.conflict("REQUOTE", "This quote is no longer current. Please ask for a new one");
    }
    if (!locked.control().paymentsOn()) {
      throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "PAYMENTS_PAUSED",
          "Refund processing is temporarily paused. You can still check existing requests");
    }

    // 3. Recheck everything the quote promised against current, locked facts.
    List<Line> lines =
        db.sql("SELECT unit_id, amount_paise FROM quote_line WHERE quote_id = ? ORDER BY unit_id").param(quoteId)
            .query(Line.class).list();
    List<UnitFacts> units = new ArrayList<>();
    for (Line line : lines) {
      if (line.unitId() == null) {
        continue;
      }
      UnitFacts unit = locked.unit(line.unitId());
      boolean ok = line.amountPaise() <= unit.availablePaise()
          && locked.verdict(unit, quote.reason(), terms.returnDays(), quote.createdAt()) == Verdict.ELIGIBLE;
      if (!ok) {
        throw ApiException.conflict("REQUOTE", "Something changed on this order. Please ask for a new quote");
      }
      units.add(unit);
    }
    String digest = digest(customer.id(), locked, quote.reason(), lines, locked.control().epoch());
    if (quote.amountPaise() > locked.capture().availablePaise() || !digest.equals(quote.digest())) {
      throw ApiException.conflict("REQUOTE", "Something changed on this order. Please ask for a new quote");
    }

    // 4. Commit the hold, the decision, and either a debit or a ticket, all together.
    Routing.Decision route = route(customer.id(), locked, units, quote.amountPaise(), terms);
    String refundId = "R" + db.sql("SELECT nextval('refund_number')").query(Long.class).single();
    db.sql("INSERT INTO refund (id, quote_id, customer_id, order_id, payment_id, reason, amount_paise, route, route_reason,"
            + " state, idempotency_key, digest, policy_epoch, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
        .params(refundId, quoteId, customer.id(), orderId, locked.capture().paymentId(), quote.reason().name(),
            quote.amountPaise(), route.automatic() ? "AUTO" : "REVIEW", route.reason(),
            route.automatic() ? "READY" : "AWAIT_REVIEW", key, digest, locked.control().epoch(), quote.createdAt())
        .update();
    for (Line line : lines) {
      db.sql("INSERT INTO refund_line (refund_id, unit_id, amount_paise) VALUES (?, ?, ?)")
          .params(refundId, line.unitId(), line.amountPaise()).update();
      if (line.unitId() != null) {
        db.sql("UPDATE order_unit SET held_paise = held_paise + ? WHERE id = ?")
            .params(line.amountPaise(), line.unitId()).update();
      }
    }
    db.sql("UPDATE capture SET held_paise = held_paise + ? WHERE payment_id = ?")
        .params(quote.amountPaise(), locked.capture().paymentId()).update();
    db.sql("UPDATE quote SET consumed_at = ? WHERE id = ?").params(locked.now(), quoteId).update();

    String ticketId = "";
    if (route.automatic()) {
      db.sql("INSERT INTO auto_debit (refund_id, customer_id, amount_paise, authorized_at) VALUES (?, ?, ?, ?)")
          .params(refundId, customer.id(), quote.amountPaise(), locked.now()).update();
    } else {
      ticketId = openTicket(refundId, digest, route.votes(), locked.now());
    }
    audit.append("customer:" + customer.id(), "issue_refund", route.automatic() ? "AUTO_APPROVED" : "REVIEW_REQUIRED",
        refundId,
        Map.of("order", orderId, "paise", quote.amountPaise(), "quote", quoteId, "why", route.reason(), "digest", digest,
            "policy", terms.version(), "ticket", ticketId));
    return refundId;
  }

  /** Approvers are drawn at random, so nobody can pick their own cases. */
  private String openTicket(String refundId, String digest, int votes, OffsetDateTime now) {
    String ticketId = "T" + db.sql("SELECT nextval('ticket_number')").query(Long.class).single();
    db.sql("INSERT INTO ticket (id, refund_id, state, required_votes, digest, created_at, expires_at)"
            + " VALUES (?, ?, 'PENDING', ?, ?, ?, ?)")
        .params(ticketId, refundId, votes, digest, now, now.plusHours(TICKET_HOURS)).update();
    int assigned =
        db.sql("INSERT INTO ticket_assignee (ticket_id, staff_id)"
                + " SELECT ?, id FROM staff WHERE role = 'APPROVER' AND active ORDER BY random() LIMIT ?")
            .params(ticketId, votes).update();
    if (assigned < votes) {
      throw new IllegalStateException("not enough active approvers");
    }
    return ticketId;
  }

  /** Customer changed their mind. Works only while nothing has been sent. */
  public RefundView withdraw(Customer customer, String refundId) {
    RefundView view = views.find(customer.id(), refundId).orElseThrow(ApiException::notFound);
    tx.run(() -> {
      ledger.lock(customer.id(), view.orderId()).orElseThrow(ApiException::notFound);
      Refund refund = ledger.lockRefund(refundId).orElseThrow(ApiException::notFound);
      if (refund.state() == RefundState.CANCELLED) {
        return null;
      }
      if (!refund.state().unsent()) {
        throw ApiException.conflict("TOO_LATE", "This refund is already being processed");
      }
      ledger.cancelUnsent(refund, "INVALIDATED", "WITHDRAWN");
      audit.append("customer:" + customer.id(), "withdraw_refund", "CANCELLED", refundId, Map.of());
      return null;
    });
    return views.find(customer.id(), refundId).orElseThrow(ApiException::notFound);
  }

  private Optional<RefundView> liveRefund(long customerId, String orderId) {
    return views.forOrder(customerId, orderId).stream().filter(r -> r.state().live()).findFirst();
  }

  private Routing.Decision route(long customerId, Locked locked, List<UnitFacts> units, long amount, PolicyTerms terms) {
    long exposure = ledger.exposure(customerId, locked.now(), terms.windowSeconds(), "");
    int nearLimit =
        db.sql("SELECT count(*) FROM refund WHERE customer_id = ? AND state <> 'CANCELLED' AND amount_paise * 10 >= ? * 9"
                + " AND amount_paise <= ? AND created_at > ?::timestamptz - interval '7 days'")
            .params(customerId, terms.directPaise(), terms.directPaise(), locked.now()).query(Integer.class).single();
    boolean repeat = units.stream().anyMatch(u -> u.refundedPaise() > 0);
    return Routing.decide(amount, exposure, nearLimit, repeat, terms);
  }

  /** What is left on each unit. Shipping comes back only when a cancelled order is refunded whole. */
  private static List<QuoteLine> priceLines(Locked locked, List<UnitFacts> chosen, Reason reason) {
    List<QuoteLine> lines = new ArrayList<>();
    for (UnitFacts unit : chosen) {
      if (unit.availablePaise() > 0) {
        lines.add(new QuoteLine(unit.id(), unit.title(), unit.availablePaise()));
      }
    }
    if (reason == Reason.CANCELLED && chosen.size() == locked.units().size()) {
      long unitsLeft = locked.units().stream().mapToLong(UnitFacts::availablePaise).sum();
      long freightLeft = locked.capture().availablePaise() - unitsLeft;
      if (freightLeft > 0) {
        lines.add(new QuoteLine(null, "Shipping", freightLeft));
      }
    }
    return lines;
  }

  private static List<QuoteLine> limitTo(List<QuoteLine> lines, long amount) {
    List<QuoteLine> limited = new ArrayList<>();
    long left = amount;
    for (QuoteLine line : lines) {
      long take = Math.min(left, line.amountPaise());
      if (take > 0) {
        limited.add(new QuoteLine(line.unitId(), line.title(), take));
      }
      left -= take;
    }
    return limited;
  }

  private static List<Line> toLines(List<QuoteLine> lines) {
    return lines.stream().map(l -> new Line(l.unitId(), l.amountPaise())).toList();
  }

  /** Binds consent and approval to exactly who, what, how much, where to, and under which rules. */
  private static String digest(long customerId, Locked locked, Reason reason, List<Line> lines, long epoch) {
    String items = lines.stream().map(l -> l.unitId() + "=" + l.amountPaise()).sorted().collect(Collectors.joining(","));
    return Hashes.sha256(
        String.join("|", "" + customerId, locked.order().id(), locked.capture().paymentId(), reason.name(), items, "" + epoch));
  }
}
