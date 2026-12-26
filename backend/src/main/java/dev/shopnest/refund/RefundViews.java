package dev.shopnest.refund;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** What a customer may see about their refunds. Never why a request was routed to review. */
@Component
@Profile("api")
public class RefundViews {
  private static final String SELECT =
      """
      SELECT r.id, r.order_id, r.amount_paise, r.state, r.reason, r.created_at, r.updated_at,
             t.id AS ticket_id, r.close_reason
        FROM refund r LEFT JOIN ticket t ON t.refund_id = r.id
       WHERE r.customer_id = ?
      """;
  private final JdbcClient db;

  public RefundViews(JdbcClient db) {
    this.db = db;
  }

  private record Row(
      String id, String orderId, long amountPaise, RefundState state, Reason reason, OffsetDateTime createdAt,
      OffsetDateTime updatedAt, String ticketId, String closeReason) {}

  public record RefundView(
      String id, String orderId, long amountPaise, RefundState state, Reason reason, OffsetDateTime createdAt,
      OffsetDateTime updatedAt, String ticketId, String closeReason, OffsetDateTime nextReviewAt, boolean withdrawable) {}

  public Optional<RefundView> find(long customerId, String refundId) {
    return db.sql(SELECT + "AND r.id = ?").params(customerId, refundId).query(Row.class).optional().map(this::view);
  }

  public List<RefundView> forOrder(long customerId, String orderId) {
    return db.sql(SELECT + "AND r.order_id = ? ORDER BY r.created_at DESC").params(customerId, orderId)
        .query(Row.class).list().stream().map(this::view).toList();
  }

  public List<RefundView> recent(long customerId, int limit) {
    return db.sql(SELECT + "ORDER BY r.created_at DESC LIMIT ?").params(customerId, limit)
        .query(Row.class).list().stream().map(this::view).toList();
  }

  private RefundView view(Row r) {
    OffsetDateTime next = r.state() == RefundState.AWAIT_REVIEW ? ApproverHours.nextOpening(OffsetDateTime.now()) : null;
    return new RefundView(r.id(), r.orderId(), r.amountPaise(), r.state(), r.reason(), r.createdAt(), r.updatedAt(),
        r.ticketId(), r.closeReason(), next, r.state().unsent());
  }
}
