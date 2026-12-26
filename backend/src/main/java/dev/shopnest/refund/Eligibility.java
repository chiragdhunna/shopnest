package dev.shopnest.refund;

import java.time.Duration;
import java.time.OffsetDateTime;

/** Pure policy rules. Reads trusted facts only and never sees anything the customer typed. */
public final class Eligibility {
  private Eligibility() {}

  public enum Verdict {
    ELIGIBLE,
    /** The claim may be valid but the warehouse has not confirmed it. No money moves. */
    NEEDS_INSPECTION,
    INSPECTION_REJECTED,
    WINDOW_CLOSED,
    LICENCE_ACTIVATED,
    NOT_DELIVERED,
    DISPUTED
  }

  public record OrderFacts(String id, long customerId, String status, boolean disputeOpen, OffsetDateTime deliveredAt) {}

  public record UnitFacts(
      long id, String title, String skuClass, long netPaise, long refundedPaise, long heldPaise, OffsetDateTime activatedAt) {
    public long availablePaise() {
      return netPaise - refundedPaise - heldPaise;
    }

    boolean digital() {
      return skuClass.equals("DIGITAL");
    }
  }

  /** What the warehouse recorded about one unit, or null when no return was opened. */
  public record ReturnCase(long unitId, Reason reason, String state, OffsetDateTime openedAt) {}

  /**
   * @param filedAt when the customer asked. A slow review queue must not use up their return window.
   */
  public static Verdict check(
      OrderFacts order, UnitFacts unit, Reason reason, ReturnCase evidence, int returnDays, OffsetDateTime filedAt) {
    if (order.disputeOpen()) {
      return Verdict.DISPUTED;
    }
    if (reason == Reason.CANCELLED) {
      return order.status().equals("CANCELLED") ? Verdict.ELIGIBLE : Verdict.NOT_DELIVERED;
    }
    if (!order.status().equals("DELIVERED") || order.deliveredAt() == null) {
      return Verdict.NOT_DELIVERED;
    }
    if (unit.digital()) {
      if (unit.activatedAt() != null) {
        return Verdict.LICENCE_ACTIVATED;
      }
      return withinWindow(order, returnDays, filedAt) ? Verdict.ELIGIBLE : Verdict.WINDOW_CLOSED;
    }
    OffsetDateTime filed = evidence == null ? filedAt : evidence.openedAt();
    if (!withinWindow(order, returnDays, filed)) {
      return Verdict.WINDOW_CLOSED;
    }
    if (evidence == null || evidence.state().equals("OPEN")) {
      return Verdict.NEEDS_INSPECTION;
    }
    return evidence.state().equals("VERIFIED") ? Verdict.ELIGIBLE : Verdict.INSPECTION_REJECTED;
  }

  /** Elapsed time, not calendar days. The last instant is included. */
  private static boolean withinWindow(OrderFacts order, int returnDays, OffsetDateTime filedAt) {
    return !filedAt.isAfter(order.deliveredAt().plus(Duration.ofHours(24L * returnDays)));
  }
}
