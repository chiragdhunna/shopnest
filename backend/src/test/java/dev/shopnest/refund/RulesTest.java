package dev.shopnest.refund;

import static dev.shopnest.refund.Eligibility.Verdict.*;
import static org.assertj.core.api.Assertions.assertThat;

import dev.shopnest.refund.Eligibility.OrderFacts;
import dev.shopnest.refund.Eligibility.ReturnCase;
import dev.shopnest.refund.Eligibility.UnitFacts;
import dev.shopnest.refund.Eligibility.Verdict;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RulesTest {
  private static final OffsetDateTime DELIVERED = OffsetDateTime.parse("2026-11-01T10:00:00+05:30");
  private static final PolicyTerms TERMS = new PolicyTerms("v", 500_000, 1_000_000, 1_000_000, 86_400, 30, "");

  private static OrderFacts order(String status, boolean disputed) {
    return new OrderFacts("SN-1", 1, status, disputed, status.equals("DELIVERED") ? DELIVERED : null);
  }

  private static UnitFacts unit(String skuClass, OffsetDateTime activated) {
    return new UnitFacts(1, "Mug", skuClass, 60_000, 0, 0, activated);
  }

  private static Verdict physical(String state, OffsetDateTime openedAt, OffsetDateTime now) {
    ReturnCase evidence = state == null ? null : new ReturnCase(1, Reason.DAMAGED, state, openedAt);
    return Eligibility.check(order("DELIVERED", false), unit("PHYSICAL", null), Reason.DAMAGED, evidence, 30, now);
  }

  @Test
  void aClaimAloneIsNeverEnough() {
    assertThat(physical(null, null, DELIVERED.plusDays(1))).isEqualTo(NEEDS_INSPECTION);
    assertThat(physical("OPEN", DELIVERED.plusDays(1), DELIVERED.plusDays(1))).isEqualTo(NEEDS_INSPECTION);
    assertThat(physical("REJECTED", DELIVERED.plusDays(1), DELIVERED.plusDays(1))).isEqualTo(INSPECTION_REJECTED);
    assertThat(physical("VERIFIED", DELIVERED.plusDays(1), DELIVERED.plusDays(1))).isEqualTo(ELIGIBLE);
  }

  @Test
  void theWindowIncludesItsLastInstant() {
    OffsetDateTime last = DELIVERED.plusHours(30 * 24);
    assertThat(physical("VERIFIED", last.minusSeconds(1), last)).isEqualTo(ELIGIBLE);
    assertThat(physical("VERIFIED", last, last)).isEqualTo(ELIGIBLE);
    assertThat(physical("VERIFIED", last.plusSeconds(1), last)).isEqualTo(WINDOW_CLOSED);
  }

  @Test
  void aSlowWarehouseDoesNotUseUpTheWindow() {
    assertThat(physical("VERIFIED", DELIVERED.plusDays(29), DELIVERED.plusDays(40))).isEqualTo(ELIGIBLE);
  }

  @Test
  void otherOrderStates() {
    assertThat(Eligibility.check(order("DELIVERED", true), unit("PHYSICAL", null), Reason.DAMAGED, null, 30, DELIVERED)).isEqualTo(DISPUTED);
    assertThat(Eligibility.check(order("SHIPPED", false), unit("PHYSICAL", null), Reason.DAMAGED, null, 30, DELIVERED)).isEqualTo(NOT_DELIVERED);
    assertThat(Eligibility.check(order("CANCELLED", false), unit("PHYSICAL", null), Reason.CANCELLED, null, 30, DELIVERED)).isEqualTo(ELIGIBLE);
    assertThat(Eligibility.check(order("DELIVERED", false), unit("PHYSICAL", null), Reason.CANCELLED, null, 30, DELIVERED)).isEqualTo(NOT_DELIVERED);
    assertThat(Eligibility.check(order("DELIVERED", false), unit("DIGITAL", DELIVERED), Reason.CHANGED_MIND, null, 30, DELIVERED)).isEqualTo(LICENCE_ACTIVATED);
    assertThat(Eligibility.check(order("DELIVERED", false), unit("DIGITAL", null), Reason.CHANGED_MIND, null, 30, DELIVERED)).isEqualTo(ELIGIBLE);
  }

  @ParameterizedTest
  @CsvSource({
    // amount, already used, near-limit count, repeat, automatic, reason, votes
    "500000,0,0,false,true,WITHIN_LIMITS,0",
    "500001,0,0,false,false,ABOVE_DIRECT_LIMIT,1",
    "500100,0,0,false,false,ABOVE_DIRECT_LIMIT,1",
    "1000000,0,0,false,false,ABOVE_DIRECT_LIMIT,1",
    "1000001,0,0,false,false,HIGH_VALUE,2",
    "400000,600000,0,false,true,WITHIN_LIMITS,0",
    "400001,600000,0,false,false,ROLLING_CAP,1",
    "1,999999,0,false,true,WITHIN_LIMITS,0",
    "2,999999,0,false,false,ROLLING_CAP,1",
    "450000,0,1,false,true,WITHIN_LIMITS,0",
    "450000,0,2,false,false,NEAR_LIMIT_PATTERN,2",
    "449999,0,2,false,true,WITHIN_LIMITS,0",
    "10000,0,0,true,false,REPEAT_CLAIM,1"
  })
  void routing(long amount, long used, int near, boolean repeat, boolean automatic, String reason, int votes) {
    assertThat(Routing.decide(amount, used, near, repeat, TERMS)).isEqualTo(new Routing.Decision(automatic, reason, votes));
  }

  @ParameterizedTest
  @CsvSource({
    "2026-12-05T21:05:00+05:30,2026-12-07T09:00+05:30", // Saturday evening waits for Monday
    "2026-12-06T12:00:00+05:30,2026-12-07T09:00+05:30", // Sunday
    "2026-12-07T08:59:59+05:30,2026-12-07T09:00+05:30",
    "2026-12-07T09:00:00+05:30,",
    "2026-12-05T20:59:59+05:30,",
    "2026-12-07T21:00:00+05:30,2026-12-08T09:00+05:30",
    "2026-12-07T03:30:00Z,"
  })
  void reviewHoursAreInIst(OffsetDateTime now, OffsetDateTime expected) {
    assertThat(ApproverHours.nextOpening(now)).isEqualTo(expected);
  }
}
