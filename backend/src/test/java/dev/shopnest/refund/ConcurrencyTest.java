package dev.shopnest.refund;

import static org.assertj.core.api.Assertions.assertThat;

import dev.shopnest.auth.Customer;
import dev.shopnest.common.ApiException;
import dev.shopnest.refund.RefundService.Offered;
import dev.shopnest.refund.RefundService.Quote;
import dev.shopnest.refund.Shop.Mode;
import dev.shopnest.worker.PaymentWorker;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

class ConcurrencyTest {

  /** Starts every task at the same moment and returns their results. */
  private static <T> List<T> race(List<Callable<T>> tasks) throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
    try {
      CountDownLatch start = new CountDownLatch(1);
      List<Future<T>> futures = new ArrayList<>();
      for (Callable<T> task : tasks) {
        futures.add(pool.submit(() -> {
          start.await();
          return task.call();
        }));
      }
      start.countDown();
      List<T> results = new ArrayList<>();
      for (Future<T> future : futures) {
        results.add(future.get());
      }
      return results;
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void twoOrdersCannotBothSpendTheLastOfTheCap() throws Exception {
    Shop shop = new Shop();
    Customer kabir = shop.base.customer("kabir@example.com");
    for (int round = 0; round < 15; round++) {
      // ₹6,000 used. ₹4,000 and ₹600 each fit alone and do not fit together.
      Quote shoes = shop.quote(kabir, "SN-10495", Reason.CHANGED_MIND, 0);
      Quote mug = shop.quote(kabir, "SN-10496", Reason.DAMAGED, 0);
      List<RefundViews.RefundView> results = race(List.of(() -> shop.confirm(kabir, shoes), () -> shop.confirm(kabir, mug)));
      assertThat(results).extracting(RefundViews.RefundView::state).containsExactlyInAnyOrder(RefundState.READY, RefundState.AWAIT_REVIEW);
      results.forEach(r -> shop.refunds.withdraw(kabir, r.id()));
    }
    shop.assertBooksBalance();
  }

  @Test
  void oneConfirmationSentManyTimesMakesOneRefund() throws Exception {
    Shop shop = new Shop();
    Customer aarav = shop.base.customer("aarav@example.com");
    Quote quote = shop.quote(aarav, "SN-10484", Reason.DAMAGED, 1);
    List<Callable<String>> taps = new ArrayList<>();
    for (int i = 0; i < 12; i++) {
      String key = i % 2 == 0 ? quote.idempotencyKey() : "other-device-" + i;
      taps.add(() -> shop.refunds.confirm(aarav, quote.quoteId(), quote.nonce(), key).id());
    }
    assertThat(new HashSet<>(race(taps))).hasSize(1);
    shop.assertBooksBalance();
  }

  @Test
  void manyWorkersSendEachRefundOnce() throws Exception {
    Shop shop = new Shop();
    Customer aarav = shop.base.customer("aarav@example.com");
    Customer meera = shop.base.customer("meera@example.com");
    Customer kabir = shop.base.customer("kabir@example.com");
    shop.confirm(aarav, shop.quote(aarav, "SN-10484", Reason.DAMAGED, 1));
    shop.confirm(meera, shop.quote(meera, "SN-10489", Reason.CHANGED_MIND, 0));
    shop.confirm(kabir, shop.quote(kabir, "SN-10495", Reason.CHANGED_MIND, 0));
    List<Callable<Void>> workers = new ArrayList<>();
    for (int i = 0; i < 6; i++) {
      PaymentWorker worker = shop.newWorker();
      workers.add(() -> {
        worker.dispatch();
        return null;
      });
    }
    race(workers);
    assertThat(shop.provider.sends).hasSize(3).doesNotHaveDuplicates();
    shop.assertBooksBalance();
  }

  /**
   * Random customers quoting, confirming, withdrawing and repeating at once while the provider
   * misbehaves. Afterwards the money rules are checked straight from the tables.
   */
  @Test
  void randomHistoriesNeverBreakAMoneyRule() throws Exception {
    Shop shop = new Shop();
    // Everything delivered recently and verified, so money rules and not eligibility decide.
    shop.base.owner.db.sql("INSERT INTO return_case (order_id, unit_id, reason, state) SELECT u.order_id, u.id, 'DAMAGED', 'VERIFIED'"
        + " FROM order_unit u JOIN orders o ON o.id = u.order_id WHERE o.status = 'DELIVERED' AND u.sku_class = 'PHYSICAL'"
        + " ON CONFLICT (unit_id, reason) DO UPDATE SET state = 'VERIFIED'").update();
    record Target(String email, String order, long unit) {}
    List<Target> targets = shop.base.owner.db.sql("SELECT c.email, o.id, u.id FROM orders o JOIN customer c ON c.id = o.customer_id"
        + " JOIN order_unit u ON u.order_id = o.id WHERE o.status = 'DELIVERED' ORDER BY u.id")
        .query((rs, i) -> new Target(rs.getString(1), rs.getString(2), rs.getLong(3))).list();

    List<Callable<Integer>> actors = new ArrayList<>();
    for (int actor = 0; actor < 8; actor++) {
      long seed = 100 + actor;
      actors.add(() -> {
        Random random = new Random(seed);
        int confirmed = 0;
        long stop = System.nanoTime() + 8_000_000_000L;
        while (System.nanoTime() < stop) {
          Target target = targets.get(random.nextInt(targets.size()));
          Customer customer = shop.base.customer(target.email());
          try {
            Long amount = random.nextInt(4) == 0 ? null : 1 + random.nextLong(80_000);
            RefundService.QuoteResult result = shop.refunds.quote(customer, target.order(), List.of(target.unit()), Reason.DAMAGED, amount);
            if (result instanceof Offered offered) {
              String id = shop.confirm(customer, offered.quote()).id();
              confirmed++;
              if (random.nextInt(4) == 0) {
                shop.confirm(customer, offered.quote());
              }
              if (random.nextInt(5) == 0) {
                shop.refunds.withdraw(customer, id);
              }
            } else if (result instanceof RefundService.AlreadyActive active && active.refund().state() == RefundState.AWAIT_REVIEW) {
              // Otherwise every order soon has a parked review and the test stops testing anything.
              shop.refunds.withdraw(customer, active.refund().id());
            }
          } catch (ApiException expected) {
            // Superseded quotes, late withdrawals and the like are normal answers.
          }
        }
        return confirmed;
      });
    }
    for (int i = 0; i < 2; i++) {
      long seed = i;
      PaymentWorker worker = shop.newWorker();
      actors.add(() -> {
        Random random = new Random(seed);
        long stop = System.nanoTime() + 9_000_000_000L;
        while (System.nanoTime() < stop) {
          shop.provider.mode = Mode.values()[random.nextInt(5)];
          worker.dispatch();
          worker.reconcile();
        }
        return 0;
      });
    }
    int confirmed = race(actors).stream().mapToInt(Integer::intValue).sum();
    assertThat(confirmed).isGreaterThan(100);

    shop.assertBooksBalance();
    assertThat(shop.provider.sends).doesNotHaveDuplicates();
    // At the moment of every automatic approval, the previous 24 hours stayed within ₹10,000.
    assertThat(shop.number("""
        SELECT count(*) FROM auto_debit d WHERE 1000000 < (
          SELECT sum(e.amount_paise) FROM auto_debit e JOIN refund r ON r.id = e.refund_id
           WHERE e.customer_id = d.customer_id AND r.state <> 'CANCELLED'
             AND e.authorized_at <= d.authorized_at AND e.authorized_at > d.authorized_at - interval '24 hours')
        """)).isZero();
    assertThat(shop.number("SELECT count(*) FROM refund WHERE route = 'AUTO' AND amount_paise > 500000")).isZero();
    assertThat(shop.number("SELECT count(*) FROM refund WHERE route = 'REVIEW' AND state NOT IN ('AWAIT_REVIEW', 'CANCELLED')")).isZero();
    assertThat(shop.base.owner.db.sql("SELECT audit_first_break() AS b").query().singleRow().get("b")).isNull();
    System.out.println("random histories: " + confirmed + " confirmed, " + shop.provider.sends.size() + " sent");
  }
}
