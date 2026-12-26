package dev.shopnest.refund;

/** Decides whether an eligible refund is automatic or needs people. It can never make one eligible. */
public final class Routing {
  private Routing() {}

  public record Decision(boolean automatic, String reason, int votes) {}

  /**
   * @param exposurePaise automatic refunds already counted in the rolling window
   * @param nearLimitCount this customer's refunds in the last 7 days worth 90% or more of the direct limit
   * @param repeatClaim a unit in this request already had a successful refund
   */
  public static Decision decide(
      long amountPaise, long exposurePaise, int nearLimitCount, boolean repeatClaim, PolicyTerms terms) {
    boolean nearLimit = amountPaise * 10 >= terms.directPaise() * 9 && amountPaise <= terms.directPaise();
    if (nearLimit && nearLimitCount >= 2) {
      return new Decision(false, "NEAR_LIMIT_PATTERN", 2);
    }
    if (amountPaise > terms.twoVotePaise()) {
      return new Decision(false, "HIGH_VALUE", 2);
    }
    if (amountPaise > terms.directPaise()) {
      return new Decision(false, "ABOVE_DIRECT_LIMIT", 1);
    }
    if (exposurePaise + amountPaise > terms.capPaise()) {
      return new Decision(false, "ROLLING_CAP", 1);
    }
    if (repeatClaim) {
      return new Decision(false, "REPEAT_CLAIM", 1);
    }
    return new Decision(true, "WITHIN_LIMITS", 0);
  }
}
