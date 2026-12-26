package dev.shopnest.store;

import dev.shopnest.auth.Customer;
import dev.shopnest.common.ApiException;
import dev.shopnest.common.Audit;
import dev.shopnest.common.Money;
import dev.shopnest.common.Tx;
import dev.shopnest.refund.Reason;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
@Profile("api")
public class OrderService {
  static final long FREIGHT_PAISE = 6_000;
  static final long FREE_FREIGHT_FROM_PAISE = 99_900;
  private static final int MAX_UNITS = 20;

  private final JdbcClient db;
  private final Tx tx;
  private final GatewayPayments payments;
  private final Audit audit;

  OrderService(JdbcClient db, Tx tx, GatewayPayments payments, Audit audit) {
    this.db = db;
    this.tx = tx;
    this.payments = payments;
    this.audit = audit;
  }

  record Item(Long productId, Integer quantity) {}

  record Totals(long grossPaise, long discountPaise, long freightPaise, long paidPaise, String coupon) {}

  private record Product(long id, String sku, String title, String skuClass, long pricePaise, String art) {}

  /** Prices always come from the database. The browser only says what and how many. */
  Totals price(List<Item> items, String couponCode) {
    return totals(units(items), couponCode);
  }

  private List<Product> units(List<Item> items) {
    if (items == null || items.isEmpty()) {
      throw ApiException.badRequest("EMPTY_CART", "Your cart is empty");
    }
    Map<Long, Integer> wanted = new TreeMap<>();
    for (Item item : items) {
      if (item.productId() == null || item.quantity() == null || item.quantity() < 1 || item.quantity() > MAX_UNITS) {
        throw ApiException.badRequest("INVALID_QUANTITY", "Choose between 1 and " + MAX_UNITS + " of each item");
      }
      wanted.merge(item.productId(), item.quantity(), Integer::sum);
    }
    if (wanted.values().stream().mapToInt(Integer::intValue).sum() > MAX_UNITS) {
      throw ApiException.badRequest("INVALID_QUANTITY", "An order can hold up to " + MAX_UNITS + " items");
    }
    List<Product> units = new ArrayList<>();
    wanted.forEach((id, quantity) -> {
      Product product = db.sql("SELECT id, sku, title, sku_class, price_paise, art FROM product WHERE id = ?").param(id)
          .query(Product.class).optional().orElseThrow(ApiException::notFound);
      for (int i = 0; i < quantity; i++) {
        units.add(product);
      }
    });
    return units;
  }

  private Totals totals(List<Product> units, String couponCode) {
    long gross = units.stream().mapToLong(Product::pricePaise).sum();
    long discount = 0;
    String coupon = couponCode == null || couponCode.isBlank() ? null : couponCode.trim().toUpperCase();
    if (coupon != null) {
      record Coupon(long discountPaise, long minGrossPaise) {}
      Coupon found = db.sql("SELECT discount_paise, min_gross_paise FROM coupon WHERE code = ? AND active").param(coupon)
          .query((rs, i) -> new Coupon(rs.getLong(1), rs.getLong(2))).optional()
          .orElseThrow(() -> ApiException.badRequest("INVALID_COUPON", "That coupon isn't valid"));
      if (gross < found.minGrossPaise()) {
        throw ApiException.badRequest("COUPON_MINIMUM", "This coupon needs a cart of " + Money.format(found.minGrossPaise()) + " or more");
      }
      discount = Math.min(found.discountPaise(), gross - 100);
    }
    boolean physical = units.stream().anyMatch(u -> u.skuClass().equals("PHYSICAL"));
    long freight = physical && gross < FREE_FREIGHT_FROM_PAISE ? FREIGHT_PAISE : 0;
    return new Totals(gross, discount, freight, gross - discount + freight, coupon);
  }

  /** @param key made by the browser once per checkout, so a double click places one order */
  String checkout(Customer customer, List<Item> items, String coupon, String shipTo, String note, String key) {
    if (shipTo == null || shipTo.isBlank() || shipTo.length() > 300 || (note != null && note.length() > 500)
        || key == null || key.length() < 8 || key.length() > 80) {
      throw ApiException.badRequest("INVALID_REQUEST", "Check your delivery address and note");
    }
    String orderId = tx.run(() -> {
      // Serialises two clicks from the same customer, so the second one finds the first order.
      db.sql("SELECT id FROM customer WHERE id = ? FOR UPDATE").param(customer.id()).query(Long.class).single();
      Optional<String> existing = db.sql("SELECT id FROM orders WHERE customer_id = ? AND checkout_key = ?")
          .params(customer.id(), key).query(String.class).optional();
      if (existing.isPresent()) {
        return existing.get();
      }
      List<Product> units = units(items);
      Totals totals = totals(units, coupon);
      for (Product unit : units) {
        int taken = db.sql("UPDATE product SET stock = stock - 1 WHERE id = ? AND stock > 0").param(unit.id()).update();
        if (taken == 0) {
          throw ApiException.conflict("OUT_OF_STOCK", unit.title() + " just sold out");
        }
      }
      String id = "SN-" + db.sql("SELECT nextval('order_number')").query(Long.class).single();
      db.sql("INSERT INTO orders (id, customer_id, checkout_key, status, gross_paise, discount_paise, freight_paise, paid_paise,"
              + " ship_to, note) VALUES (?, ?, ?, 'PENDING_PAYMENT', ?, ?, ?, ?, ?, ?)")
          .params(id, customer.id(), key, totals.grossPaise(), totals.discountPaise(), totals.freightPaise(), totals.paidPaise(),
              shipTo.trim(), note)
          .update();
      // Fix each unit's share of the coupon now. Refunds use these amounts and never today's price.
      List<Long> discounts = Money.allocate(totals.discountPaise(), units.stream().map(Product::pricePaise).toList());
      for (int i = 0; i < units.size(); i++) {
        Product unit = units.get(i);
        db.sql("INSERT INTO order_unit (order_id, sku, title, sku_class, art, gross_paise, net_paise) VALUES (?, ?, ?, ?, ?, ?, ?)")
            .params(id, unit.sku(), unit.title(), unit.skuClass(), unit.art(), unit.pricePaise(), unit.pricePaise() - discounts.get(i))
            .update();
      }
      return id;
    });
    pay(customer, orderId);
    return orderId;
  }

  /** Captures payment for a saved order. Repeating it is harmless. */
  void pay(Customer customer, String orderId) {
    record Due(String status, long paidPaise) {}
    Due due = db.sql("SELECT status, paid_paise FROM orders WHERE id = ? AND customer_id = ?").params(orderId, customer.id())
        .query((rs, i) -> new Due(rs.getString(1), rs.getLong(2))).optional().orElseThrow(ApiException::notFound);
    if (!due.status().equals("PENDING_PAYMENT")) {
      return;
    }
    String paymentId = payments.capture(orderId, due.paidPaise());
    tx.run(() -> {
      // An order with only digital items has nothing to ship: it is delivered at once.
      int moved = db.sql("""
          UPDATE orders o SET version = version + 1,
                 status = CASE WHEN d.digital THEN 'DELIVERED' ELSE 'PAID' END,
                 delivered_at = CASE WHEN d.digital THEN now() END
            FROM (SELECT bool_and(sku_class = 'DIGITAL') AS digital FROM order_unit WHERE order_id = ?) d
           WHERE o.id = ? AND o.status = 'PENDING_PAYMENT'
          """).params(orderId, orderId).update();
      if (moved == 1) {
        db.sql("INSERT INTO capture (payment_id, order_id, amount_paise) VALUES (?, ?, ?)")
            .params(paymentId, orderId, due.paidPaise()).update();
        audit.append("customer:" + customer.id(), "place_order", "PAID", orderId, Map.of("paise", due.paidPaise()));
      }
      return null;
    });
  }

  void cancel(Customer customer, String orderId) {
    tx.run(() -> {
      db.sql("SELECT id FROM customer WHERE id = ? FOR UPDATE").param(customer.id()).query(Long.class).single();
      String status = db.sql("SELECT status FROM orders WHERE id = ? AND customer_id = ? FOR UPDATE").params(orderId, customer.id())
          .query(String.class).optional().orElseThrow(ApiException::notFound);
      if (status.equals("CANCELLED")) {
        return null;
      }
      if (!status.equals("PAID")) {
        throw ApiException.conflict("CANNOT_CANCEL", "Only orders that haven't shipped can be cancelled");
      }
      db.sql("UPDATE orders SET status = 'CANCELLED', cancelled_at = now(), version = version + 1 WHERE id = ?").param(orderId).update();
      db.sql("UPDATE product p SET stock = stock + u.n FROM (SELECT sku, count(*) AS n FROM order_unit WHERE order_id = ? GROUP BY sku) u"
          + " WHERE p.sku = u.sku").param(orderId).update();
      audit.append("customer:" + customer.id(), "cancel_order", "CANCELLED", orderId, Map.of());
      return null;
    });
  }

  void activate(Customer customer, String orderId, long unitId) {
    int done = db.sql("UPDATE order_unit u SET activated_at = now() FROM orders o WHERE u.id = ? AND u.order_id = o.id AND o.id = ?"
            + " AND o.customer_id = ? AND o.status = 'DELIVERED' AND u.sku_class = 'DIGITAL' AND u.activated_at IS NULL"
            + " AND u.refunded_paise = 0 AND u.held_paise = 0")
        .params(unitId, orderId, customer.id()).update();
    if (done == 0) {
      throw ApiException.conflict("CANNOT_ACTIVATE", "This licence can't be activated");
    }
  }

  /** Records a claim and asks the warehouse to check it. A claim on its own never moves money. */
  public void openReturn(Customer customer, String orderId, List<Long> unitIds, Reason reason) {
    if (reason == Reason.CANCELLED || unitIds == null || unitIds.isEmpty() || unitIds.size() > MAX_UNITS) {
      throw ApiException.badRequest("INVALID_REQUEST", "Choose the items and what went wrong");
    }
    tx.run(() -> {
      for (long unitId : unitIds) {
        int owned = db.sql("SELECT count(*) FROM order_unit u JOIN orders o ON o.id = u.order_id WHERE u.id = ? AND o.id = ?"
                + " AND o.customer_id = ? AND o.status = 'DELIVERED' AND u.sku_class = 'PHYSICAL'")
            .params(unitId, orderId, customer.id()).query(Integer.class).single();
        if (owned == 0) {
          throw ApiException.notFound();
        }
        db.sql("INSERT INTO return_case (order_id, unit_id, reason) VALUES (?, ?, ?) ON CONFLICT (unit_id, reason) DO NOTHING")
            .params(orderId, unitId, reason.name()).update();
      }
      audit.append("customer:" + customer.id(), "open_return", "OPEN", orderId, Map.of("units", unitIds, "reason", reason));
      return null;
    });
  }
}
