package dev.shopnest.store;

import dev.shopnest.refund.RefundViews;
import dev.shopnest.refund.RefundViews.RefundView;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Read models scoped to one owner. There is no note here: the database refuses to return it. */
@Component
@Profile("api")
public class OrderViews {
  private static final String COLUMNS =
      "SELECT id, status, gross_paise, discount_paise, freight_paise, paid_paise, dispute_open, placed_at, shipped_at,"
          + " delivered_at, cancelled_at FROM orders WHERE customer_id = ? ";
  private final JdbcClient db;
  private final RefundViews refunds;

  OrderViews(JdbcClient db, RefundViews refunds) {
    this.db = db;
    this.refunds = refunds;
  }

  public record Unit(
      long id, String title, String art, String skuClass, long netPaise, long refundedPaise, long heldPaise,
      OffsetDateTime activatedAt, String returnState) {}

  private record Row(
      String id, String status, long grossPaise, long discountPaise, long freightPaise, long paidPaise, boolean disputeOpen,
      OffsetDateTime placedAt, OffsetDateTime shippedAt, OffsetDateTime deliveredAt, OffsetDateTime cancelledAt) {}

  public record OrderView(
      String id, String status, long grossPaise, long discountPaise, long freightPaise, long paidPaise,
      OffsetDateTime placedAt, OffsetDateTime shippedAt, OffsetDateTime deliveredAt, OffsetDateTime cancelledAt,
      List<Unit> units, List<RefundView> refunds) {}

  /** Empty for a missing order and for someone else's. Callers must not tell the two apart. */
  public Optional<OrderView> find(long customerId, String orderId) {
    return db.sql(COLUMNS + "AND id = ?").params(customerId, orderId).query(Row.class).optional()
        .map(row -> view(customerId, row));
  }

  public List<OrderView> list(long customerId, int limit) {
    return db.sql(COLUMNS + "ORDER BY placed_at DESC LIMIT ?").params(customerId, limit).query(Row.class).list().stream()
        .map(row -> view(customerId, row)).toList();
  }

  private OrderView view(long customerId, Row o) {
    List<Unit> units =
        db.sql("""
            SELECT u.id, u.title, u.art, u.sku_class, u.net_paise, u.refunded_paise, u.held_paise, u.activated_at,
                   (SELECT c.state FROM return_case c WHERE c.unit_id = u.id ORDER BY c.opened_at DESC LIMIT 1) AS return_state
              FROM order_unit u WHERE u.order_id = ? ORDER BY u.id
            """).param(o.id()).query(Unit.class).list();
    return new OrderView(o.id(), o.status(), o.grossPaise(), o.discountPaise(), o.freightPaise(), o.paidPaise(), o.placedAt(),
        o.shippedAt(), o.deliveredAt(), o.cancelledAt(), units, refunds.forOrder(customerId, o.id()));
  }
}
