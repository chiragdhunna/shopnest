package dev.shopnest.refund;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.shopnest.auth.Customer;
import dev.shopnest.common.ApiException;
import dev.shopnest.refund.Eligibility.Verdict;
import dev.shopnest.refund.RefundService.NotEligible;
import dev.shopnest.refund.RefundService.Quote;
import dev.shopnest.refund.RefundViews.RefundView;
import dev.shopnest.refund.Shop.Mode;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Each test gets its own database, and ends with the books checked against the refunds. */
class RefundFlowTest {
  private Shop shop;
  private Customer aarav;
  private Customer meera;
  private Customer kabir;
  private Customer zoya;

  @BeforeEach
  void open() throws Exception {
    shop = new Shop();
    aarav = shop.base.customer("aarav@example.com");
    meera = shop.base.customer("meera@example.com");
    kabir = shop.base.customer("kabir@example.com");
    zoya = shop.base.customer("zoya@example.com");
  }

  @AfterEach
  void booksBalance() {
    shop.assertBooksBalance();
    assertThat(shop.base.owner.db.sql("SELECT audit_first_break() AS b").query().singleRow().get("b")).isNull();
    shop.base.close();
  }

  @Test
  void aDamagedMugIsRefundedAtWhatWasPaidForIt() {
    Quote quote = shop.quote(aarav, "SN-10484", Reason.DAMAGED, 1);
    assertThat(quote.amountPaise()).isEqualTo(54_000); // ₹600 less its ₹60 share of the coupon
    RefundView refund = shop.confirm(aarav, quote);
    assertThat(refund.state()).isEqualTo(RefundState.READY);
    shop.worker.dispatch();
    assertThat(shop.state(refund.id())).isEqualTo(RefundState.SUCCESS);
    assertThat(shop.provider.sends).containsExactly(refund.id());
  }

  @Test
  void anEarlierPartialRefundIsSubtractedAndARepeatClaimIsReviewed() {
    shop.base.owner.db.sql("INSERT INTO return_case (order_id, unit_id, reason, state) VALUES ('SN-10484', ?, 'DAMAGED', 'VERIFIED')")
        .param(shop.base.unit("SN-10484", 0)).update();
    Quote quote = shop.quote(aarav, "SN-10484", Reason.DAMAGED, 0);
    assertThat(quote.amountPaise()).isEqualTo(70_000);
    assertThat(shop.confirm(aarav, quote).state()).isEqualTo(RefundState.AWAIT_REVIEW);
  }

  @Test
  void aMixedSelectionIsExplainedAndNotQuietlyShrunk() {
    var result = shop.refunds.quote(aarav, "SN-10484", List.of(shop.base.unit("SN-10484", 1), shop.base.unit("SN-10484", 2)), Reason.DAMAGED, null);
    assertThat(result).isInstanceOfSatisfying(NotEligible.class,
        r -> assertThat(r.verdicts()).containsOnly(java.util.Map.entry(shop.base.unit("SN-10484", 2), Verdict.NEEDS_INSPECTION)));
  }

  @Test
  void theDirectLimitIsExact() {
    assertThat(shop.confirm(meera, shop.quote(meera, "SN-10489", Reason.CHANGED_MIND, 0)).state()).isEqualTo(RefundState.READY);
    assertThat(shop.confirm(zoya, shop.quote(zoya, "SN-10490", Reason.CHANGED_MIND, 0)).state()).isEqualTo(RefundState.AWAIT_REVIEW);
  }

  @Test
  void ineligibleOrdersAreRefused() {
    assertVerdict(meera, "SN-10486", Reason.CHANGED_MIND, Verdict.WINDOW_CLOSED);
    assertVerdict(meera, "SN-10487", Reason.CHANGED_MIND, Verdict.LICENCE_ACTIVATED);
    assertVerdict(shop.base.customer("nila@example.com"), "SN-10502", Reason.DAMAGED, Verdict.DISPUTED);
    assertVerdict(shop.base.customer("nila@example.com"), "SN-10503", Reason.DAMAGED, Verdict.INSPECTION_REJECTED);
    assertVerdict(aarav, "SN-10482", Reason.DAMAGED, Verdict.NOT_DELIVERED);
  }

  private void assertVerdict(Customer who, String order, Reason reason, Verdict verdict) {
    assertThat(shop.refunds.quote(who, order, List.of(shop.base.unit(order, 0)), reason, null))
        .isInstanceOfSatisfying(NotEligible.class, r -> assertThat(r.verdicts().values()).containsExactly(verdict));
  }

  @Test
  void someoneElsesOrderLooksExactlyLikeAMissingOne() {
    assertThatThrownBy(() -> shop.quote(meera, "SN-10484", Reason.DAMAGED, 1)).isInstanceOf(ApiException.class).hasMessage(ApiException.notFound().getMessage());
    assertThatThrownBy(() -> shop.refunds.quote(meera, "SN-99999", List.of(1L), Reason.DAMAGED, null)).isInstanceOf(ApiException.class).hasMessage(ApiException.notFound().getMessage());
    Quote quote = shop.quote(aarav, "SN-10484", Reason.DAMAGED, 1);
    assertThatThrownBy(() -> shop.confirm(meera, quote)).isInstanceOf(ApiException.class).hasMessage(ApiException.notFound().getMessage());
  }

  @Test
  void consentNeedsTheCardsNonceInTheSameSession() {
    Quote quote = shop.quote(aarav, "SN-10484", Reason.DAMAGED, 1);
    assertThatThrownBy(() -> shop.refunds.confirm(aarav, quote.quoteId(), "yes", quote.idempotencyKey())).isInstanceOf(ApiException.class);
    Customer otherSession = new Customer(aarav.id(), "", "another-session", "");
    assertThatThrownBy(() -> shop.confirm(otherSession, quote)).isInstanceOf(ApiException.class);
    assertThat(shop.number("SELECT count(*) FROM refund WHERE order_id = 'SN-10484' AND state <> 'SUCCESS'")).isZero();
  }

  @Test
  void repeatsReturnTheSameRefundAndAReusedKeyIsRefused() {
    Quote quote = shop.quote(aarav, "SN-10484", Reason.DAMAGED, 1);
    RefundView first = shop.confirm(aarav, quote);
    assertThat(shop.confirm(aarav, quote).id()).isEqualTo(first.id());
    assertThat(shop.refunds.confirm(aarav, quote.quoteId(), quote.nonce(), "a-new-key").id()).isEqualTo(first.id());
    Quote other = shop.quote(aarav, "SN-10485", Reason.CHANGED_MIND, 0);
    assertThatThrownBy(() -> shop.refunds.confirm(aarav, other.quoteId(), other.nonce(), quote.idempotencyKey()))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("KEY_REUSED"));
  }

  @Test
  void aNewerOrExpiredQuoteReplacesTheOldOne() {
    Quote old = shop.quote(aarav, "SN-10484", Reason.DAMAGED, 1);
    Quote current = shop.quote(aarav, "SN-10484", Reason.DAMAGED, 1);
    assertRequote(aarav, old);
    shop.base.owner.db.sql("UPDATE quote SET expires_at = now() - interval '1 second' WHERE id = ?").param(current.quoteId()).update();
    assertRequote(aarav, current);
  }

  private void assertRequote(Customer who, Quote quote) {
    assertThatThrownBy(() -> shop.confirm(who, quote)).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("REQUOTE"));
  }

  @Test
  void theCapIsARollingWindowNotACalendarDay() {
    // Kabir already has ₹6,000 in the last day. ₹4,000 fits exactly.
    RefundView shoes = shop.confirm(kabir, shop.quote(kabir, "SN-10495", Reason.CHANGED_MIND, 0));
    assertThat(shoes.state()).isEqualTo(RefundState.READY);
    RefundView mug = shop.confirm(kabir, shop.quote(kabir, "SN-10496", Reason.DAMAGED, 0));
    assertThat(mug.state()).isEqualTo(RefundState.AWAIT_REVIEW);
    shop.refunds.withdraw(kabir, mug.id());

    shop.base.owner.db.sql("UPDATE auto_debit SET authorized_at = authorized_at - interval '24 hours' WHERE refund_id <> ?").param(shoes.id()).update();
    assertThat(shop.confirm(kabir, shop.quote(kabir, "SN-10496", Reason.DAMAGED, 0)).state()).isEqualTo(RefundState.READY);
  }

  @Test
  void anOldRefundWithNoKnownOutcomeStillCounts() {
    shop.provider.mode = Mode.LOST_REQUEST;
    RefundView shoes = shop.confirm(kabir, shop.quote(kabir, "SN-10495", Reason.CHANGED_MIND, 0));
    shop.worker.dispatch();
    shop.base.owner.db.sql("UPDATE auto_debit SET authorized_at = now() - interval '3 days' WHERE refund_id = ?").param(shoes.id()).update();
    assertThat(shop.state(shoes.id())).isEqualTo(RefundState.UNKNOWN);
    assertThat(shop.confirm(kabir, shop.quote(kabir, "SN-10496", Reason.DAMAGED, 0)).state()).isEqualTo(RefundState.AWAIT_REVIEW);
  }

  @Test
  void aLostReplyIsLookedUpAndNeverSentAgain() {
    shop.provider.mode = Mode.LOST_REPLY;
    RefundView refund = shop.confirm(kabir, shop.quote(kabir, "SN-10495", Reason.CHANGED_MIND, 0));
    shop.worker.dispatch();
    assertThat(shop.state(refund.id())).isEqualTo(RefundState.UNKNOWN);
    // The customer comes back on another device. They get the same request, not a new one.
    Customer phone = new Customer(kabir.id(), "", "phone-session", "");
    assertThat(shop.refunds.quote(phone, "SN-10495", List.of(shop.base.unit("SN-10495", 0)), Reason.CHANGED_MIND, null))
        .isInstanceOfSatisfying(RefundService.AlreadyActive.class, a -> assertThat(a.refund().id()).isEqualTo(refund.id()));
    shop.worker.dispatch();
    shop.worker.reconcile();
    assertThat(shop.state(refund.id())).isEqualTo(RefundState.SUCCESS);
    assertThat(shop.provider.sends).hasSize(1);
  }

  @Test
  void anUnprovenOutcomeKeepsTheHoldAndGoesToFinance() {
    shop.provider.mode = Mode.LOST_REQUEST;
    RefundView refund = shop.confirm(aarav, shop.quote(aarav, "SN-10484", Reason.DAMAGED, 1));
    shop.worker.dispatch();
    for (int i = 0; i < 6; i++) {
      shop.base.owner.db.sql("UPDATE refund SET next_inquiry_at = now() WHERE id = ?").param(refund.id()).update();
      shop.worker.reconcile();
    }
    assertThat(shop.state(refund.id())).isEqualTo(RefundState.UNKNOWN);
    assertThat(shop.number("SELECT held_paise FROM capture WHERE order_id = 'SN-10484'")).isEqualTo(54_000);
    assertThat(shop.number("SELECT count(*) FROM support_case WHERE kind = 'FINANCE' AND refund_id = ?", refund.id())).isOne();
    assertThat(shop.provider.sends).hasSize(1);
    assertThatThrownBy(() -> shop.refunds.withdraw(aarav, refund.id())).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("TOO_LATE"));
  }

  @Test
  void aWorkerThatDiedAfterCommittingSendingIsRecoveredByInquiry() {
    RefundView refund = shop.confirm(aarav, shop.quote(aarav, "SN-10484", Reason.DAMAGED, 1));
    shop.base.worker.db.sql("UPDATE refund SET state = 'SENDING', sending_at = now() - interval '1 minute' WHERE id = ?").param(refund.id()).update();
    shop.newWorker().dispatch();
    shop.newWorker().reconcile();
    assertThat(shop.state(refund.id())).isEqualTo(RefundState.UNKNOWN);
    assertThat(shop.provider.sends).isEmpty();
  }

  @Test
  void pendingSettlesLaterAndFailureGivesTheMoneyBack() {
    shop.provider.mode = Mode.PENDING;
    RefundView pending = shop.confirm(aarav, shop.quote(aarav, "SN-10484", Reason.DAMAGED, 1));
    shop.worker.dispatch();
    assertThat(shop.state(pending.id())).isEqualTo(RefundState.PENDING_PROVIDER);
    shop.provider.settle(pending.id(), "SUCCESS");
    shop.worker.reconcile();
    assertThat(shop.state(pending.id())).isEqualTo(RefundState.SUCCESS);

    shop.provider.mode = Mode.FAIL;
    RefundView failed = shop.confirm(kabir, shop.quote(kabir, "SN-10495", Reason.CHANGED_MIND, 0));
    shop.worker.dispatch();
    assertThat(shop.state(failed.id())).isEqualTo(RefundState.FAILED_FINAL);
    assertThat(shop.number("SELECT held_paise + refunded_paise FROM capture WHERE order_id = 'SN-10495'")).isZero();
  }

  @Test
  void aProviderRecordForAnotherAmountIsNotAccepted() {
    shop.provider.mode = Mode.WRONG_AMOUNT;
    RefundView refund = shop.confirm(aarav, shop.quote(aarav, "SN-10484", Reason.DAMAGED, 1));
    shop.worker.dispatch();
    assertThat(shop.state(refund.id())).isEqualTo(RefundState.UNKNOWN);
    assertThat(shop.number("SELECT count(*) FROM support_case WHERE kind = 'FINANCE'")).isOne();
  }

  @Test
  void highValueNeedsTwoDifferentPeople() {
    RefundView refund = shop.confirm(aarav, shop.quote(aarav, "SN-10485", Reason.CHANGED_MIND, 0));
    assertThat(refund.state()).isEqualTo(RefundState.AWAIT_REVIEW);
    long first = shop.number("SELECT min(staff_id) FROM ticket_assignee WHERE ticket_id = ?", refund.ticketId());
    shop.vote(first, refund.ticketId(), true);
    shop.worker.dispatch();
    assertThat(shop.state(refund.id())).isEqualTo(RefundState.AWAIT_REVIEW);
    assertThatThrownBy(() -> shop.vote(first, refund.ticketId(), true)).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("ALREADY_VOTED"));
    long second = shop.number("SELECT max(staff_id) FROM ticket_assignee WHERE ticket_id = ?", refund.ticketId());
    shop.vote(second, refund.ticketId(), true);
    shop.worker.dispatch();
    assertThat(shop.state(refund.id())).isEqualTo(RefundState.SUCCESS);
    // A reviewed refund does not use up the automatic cap.
    assertThat(shop.number("SELECT count(*) FROM auto_debit WHERE refund_id = ?", refund.id())).isZero();
  }

  @Test
  void rejectionAndStaleVotes() {
    RefundView refund = shop.confirm(zoya, shop.quote(zoya, "SN-10490", Reason.CHANGED_MIND, 0));
    long assigned = shop.number("SELECT staff_id FROM ticket_assignee WHERE ticket_id = ?", refund.ticketId());
    long outsider = shop.number("SELECT min(id) FROM staff WHERE role = 'APPROVER' AND id <> ?", assigned);
    assertThatThrownBy(() -> shop.vote(outsider, refund.ticketId(), true)).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> shop.approvals.vote(shop.staff(assigned), refund.ticketId(), true, 99, "x", shop.freshCode(assigned)))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("STALE_TICKET"));
    assertThatThrownBy(() -> shop.approvals.vote(shop.staff(assigned), refund.ticketId(), true, 1, "x", "000000")).isInstanceOf(ApiException.class);
    shop.decide(refund.ticketId(), false);
    assertThat(shop.state(refund.id())).isEqualTo(RefundState.CANCELLED);
    shop.worker.dispatch();
    assertThat(shop.provider.sends).isEmpty();
  }

  @Test
  void aChargebackBetweenApprovalAndSendStopsThePayment() {
    RefundView refund = shop.confirm(zoya, shop.quote(zoya, "SN-10490", Reason.CHANGED_MIND, 0));
    shop.decide(refund.ticketId(), true);
    assertThat(shop.state(refund.id())).isEqualTo(RefundState.READY);
    shop.base.owner.db.sql("UPDATE orders SET dispute_open = TRUE WHERE id = 'SN-10490'").update();
    shop.worker.dispatch();
    assertThat(shop.state(refund.id())).isEqualTo(RefundState.CANCELLED);
    assertThat(shop.provider.sends).isEmpty();
  }

  @Test
  void anApproverWhoLostTheRoleNoLongerCounts() {
    RefundView refund = shop.confirm(zoya, shop.quote(zoya, "SN-10490", Reason.CHANGED_MIND, 0));
    shop.decide(refund.ticketId(), true);
    shop.base.owner.db.sql("UPDATE staff SET active = FALSE WHERE id IN (SELECT staff_id FROM vote WHERE ticket_id = ?)").param(refund.ticketId()).update();
    shop.worker.dispatch();
    assertThat(shop.state(refund.id())).isEqualTo(RefundState.CANCELLED);
  }

  @Test
  void aPolicyReleaseMakesUnsentRefundsAndOpenQuotesStale() {
    RefundView ready = shop.confirm(meera, shop.quote(meera, "SN-10489", Reason.CHANGED_MIND, 0));
    Quote open = shop.quote(aarav, "SN-10484", Reason.DAMAGED, 1);
    shop.base.owner.db.sql("UPDATE control SET epoch = epoch + 1").update();
    shop.worker.dispatch();
    assertThat(shop.state(ready.id())).isEqualTo(RefundState.CANCELLED);
    assertRequote(aarav, open);
    assertThat(shop.provider.sends).isEmpty();
  }

  @Test
  void aTamperedPolicyStopsRefundsInsteadOfRaisingTheLimit() {
    Quote quote = shop.quote(aarav, "SN-10485", Reason.CHANGED_MIND, 0);
    shop.base.owner.db.sql("UPDATE policy_bundle SET direct_paise = 99999999").update();
    assertThatThrownBy(() -> shop.confirm(aarav, quote)).isInstanceOf(PolicyRegistry.UntrustedPolicy.class);
  }

  @Test
  void theStopSwitchBlocksNewRequestsAndSendsButNotLookups() {
    shop.provider.mode = Mode.LOST_REPLY;
    RefundView sent = shop.confirm(kabir, shop.quote(kabir, "SN-10495", Reason.CHANGED_MIND, 0));
    shop.worker.dispatch();
    RefundView ready = shop.confirm(meera, shop.quote(meera, "SN-10489", Reason.CHANGED_MIND, 0));
    Quote open = shop.quote(aarav, "SN-10484", Reason.DAMAGED, 1);
    shop.base.owner.db.sql("UPDATE control SET payments_on = FALSE").update();

    assertThatThrownBy(() -> shop.confirm(aarav, open)).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("PAYMENTS_PAUSED"));
    shop.worker.dispatch();
    shop.worker.reconcile();
    assertThat(shop.state(ready.id())).isEqualTo(RefundState.READY);
    assertThat(shop.state(sent.id())).isEqualTo(RefundState.SUCCESS);
    assertThat(shop.provider.sends).containsExactly(sent.id());
  }

  @Test
  void cancellingBeforeShippingReturnsTheShippingCharge() {
    shop.base.owner.db.sql("UPDATE orders SET status = 'CANCELLED', cancelled_at = now() WHERE id = 'SN-10492'").update();
    assertThat(shop.quote(zoya, "SN-10492", Reason.CHANGED_MIND, 0).reason()).isEqualTo(Reason.CANCELLED);
    shop.base.owner.db.sql("UPDATE orders SET status = 'CANCELLED', cancelled_at = now(), dispute_open = FALSE WHERE id = 'SN-10496'").update();
    assertThat(shop.quote(kabir, "SN-10496", Reason.CANCELLED, 0).amountPaise()).isEqualTo(66_000);
  }

  @Test
  void anUnansweredTicketLapsesAndReleasesItsHold() {
    RefundView refund = shop.confirm(zoya, shop.quote(zoya, "SN-10490", Reason.CHANGED_MIND, 0));
    shop.base.owner.db.sql("ALTER TABLE ticket DISABLE TRIGGER guard_ticket").update();
    shop.base.owner.db.sql("UPDATE ticket SET expires_at = now() - interval '1 second' WHERE id = ?").param(refund.ticketId()).update();
    shop.base.owner.db.sql("ALTER TABLE ticket ENABLE TRIGGER guard_ticket").update();
    shop.approvals.expireOldTickets();
    assertThat(shop.state(refund.id())).isEqualTo(RefundState.CANCELLED);
  }
}
