package dev.shopnest.store;

import dev.shopnest.auth.Staff;
import dev.shopnest.common.ApiException;
import dev.shopnest.common.Audit;
import dev.shopnest.common.Tx;
import dev.shopnest.refund.RefundLedger;
import dev.shopnest.refund.RefundLedger.Refund;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Fulfilment desk: shipping, delivery, warehouse inspections and bank disputes. No refunds here. */
@RestController
@Profile("api")
class AdminController {
  private final JdbcClient db;
  private final Tx tx;
  private final RefundLedger ledger;
  private final GatewayPayments gateway;
  private final Audit audit;

  AdminController(JdbcClient db, Tx tx, RefundLedger ledger, GatewayPayments gateway, Audit audit) {
    this.db = db;
    this.tx = tx;
    this.ledger = ledger;
    this.gateway = gateway;
    this.audit = audit;
  }

  record OrderRow(String id, String status, long paidPaise, boolean disputeOpen, OffsetDateTime placedAt, String items) {}

  record Inspection(long id, String orderId, String title, String reason, String state, OffsetDateTime openedAt) {}

  record CaseRow(String id, String kind, String orderId, String refundId, String summary, String state, OffsetDateTime createdAt) {}

  record Finding(Boolean verified) {}

  record Mode(String mode) {}

  @GetMapping("/api/staff/admin/orders")
  List<OrderRow> orders() {
    return db.sql("SELECT o.id, o.status, o.paid_paise, o.dispute_open, o.placed_at,"
            + " (SELECT string_agg(u.title, ', ' ORDER BY u.id) FROM order_unit u WHERE u.order_id = o.id) AS items"
            + " FROM orders o ORDER BY o.placed_at DESC LIMIT 100")
        .query(OrderRow.class).list();
  }

  @PostMapping("/api/staff/admin/orders/{id}/ship")
  void ship(@AuthenticationPrincipal Staff staff, @PathVariable String id) {
    move(staff, id, "PAID", "SHIPPED", "shipped_at");
  }

  @PostMapping("/api/staff/admin/orders/{id}/deliver")
  void deliver(@AuthenticationPrincipal Staff staff, @PathVariable String id) {
    move(staff, id, "SHIPPED", "DELIVERED", "delivered_at");
  }

  private void move(Staff staff, String id, String from, String to, String column) {
    tx.run(() -> {
      int moved = db.sql("UPDATE orders SET status = ?, " + column + " = now(), version = version + 1 WHERE id = ? AND status = ?")
          .params(to, id, from).update();
      if (moved == 0) {
        throw ApiException.conflict("WRONG_STATE", "Only a " + from.toLowerCase() + " order can be marked " + to.toLowerCase());
      }
      audit.append(staff.actor(), "move_order", to, id, Map.of());
      return null;
    });
  }

  @GetMapping("/api/staff/admin/inspections")
  List<Inspection> inspections() {
    return db.sql("SELECT c.id, c.order_id, u.title, c.reason, c.state, c.opened_at FROM return_case c"
            + " JOIN order_unit u ON u.id = c.unit_id ORDER BY c.state = 'OPEN' DESC, c.opened_at DESC LIMIT 100")
        .query(Inspection.class).list();
  }

  @PostMapping("/api/staff/admin/inspections/{id}")
  void inspect(@AuthenticationPrincipal Staff staff, @PathVariable long id, @RequestBody Finding finding) {
    if (finding.verified() == null) {
      throw ApiException.badRequest("MISSING_FIELD", "Say what the inspection found");
    }
    String state = finding.verified() ? "VERIFIED" : "REJECTED";
    tx.run(() -> {
      int done = db.sql("UPDATE return_case SET state = ?, decided_at = now(), decided_by = ? WHERE id = ? AND state = 'OPEN'")
          .params(state, staff.id(), id).update();
      if (done == 0) {
        throw ApiException.conflict("WRONG_STATE", "This inspection was already recorded");
      }
      audit.append(staff.actor(), "inspect_return", state, "case:" + id, Map.of());
      return null;
    });
  }

  /** The bank says the customer opened a chargeback. Any refund not yet sent is stopped. */
  @PostMapping("/api/staff/admin/orders/{id}/dispute")
  void dispute(@AuthenticationPrincipal Staff staff, @PathVariable String id) {
    long customerId = db.sql("SELECT customer_id FROM orders WHERE id = ?").param(id).query(Long.class).optional()
        .orElseThrow(ApiException::notFound);
    tx.run(() -> {
      ledger.lock(customerId, id).orElseThrow(ApiException::notFound);
      db.sql("UPDATE orders SET dispute_open = TRUE, version = version + 1 WHERE id = ?").param(id).update();
      Optional<String> live = db.sql("SELECT id FROM refund WHERE order_id = ? AND state IN ('AWAIT_REVIEW', 'READY')").param(id)
          .query(String.class).optional();
      if (live.isPresent()) {
        Refund refund = ledger.lockRefund(live.get()).orElseThrow();
        if (refund.state().unsent()) {
          ledger.cancelUnsent(refund, "INVALIDATED", "DISPUTED");
        }
      }
      audit.append(staff.actor(), "open_dispute", "FROZEN", id, Map.of("stopped", live.orElse("")));
      return null;
    });
  }

  @GetMapping("/api/staff/admin/cases")
  List<CaseRow> cases() {
    return db.sql("SELECT id, kind, order_id, refund_id, summary, state, created_at FROM support_case"
            + " ORDER BY state = 'OPEN' DESC, created_at DESC LIMIT 100").query(CaseRow.class).list();
  }

  @PostMapping("/api/staff/admin/cases/{id}/close")
  void closeCase(@AuthenticationPrincipal Staff staff, @PathVariable String id) {
    tx.run(() -> {
      db.sql("UPDATE support_case SET state = 'CLOSED' WHERE id = ?").param(id).update();
      audit.append(staff.actor(), "close_case", "CLOSED", id, Map.of());
      return null;
    });
  }

  @GetMapping("/api/staff/admin/gateway")
  Mode gatewayMode() {
    return new Mode(gateway.simulation());
  }

  @PostMapping("/api/staff/admin/gateway")
  void setGatewayMode(@AuthenticationPrincipal Staff staff, @RequestBody Mode body) {
    gateway.simulate(String.valueOf(body.mode()));
    audit.append(staff.actor(), "simulate_gateway", String.valueOf(body.mode()), null, Map.of());
  }
}
