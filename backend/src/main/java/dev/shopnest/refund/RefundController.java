package dev.shopnest.refund;

import dev.shopnest.auth.Customer;
import dev.shopnest.auth.Staff;
import dev.shopnest.common.ApiException;
import dev.shopnest.refund.ApprovalService.TicketView;
import dev.shopnest.refund.RefundViews.RefundView;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("api")
class RefundController {
  private final RefundService refunds;
  private final RefundViews views;
  private final ApprovalService approvals;

  RefundController(RefundService refunds, RefundViews views, ApprovalService approvals) {
    this.refunds = refunds;
    this.views = views;
    this.approvals = approvals;
  }

  record Confirm(String quoteId, String nonce) {}

  record Vote(String decision, Integer version, String digest, String code) {}

  @PostMapping("/api/refunds")
  RefundView confirm(@AuthenticationPrincipal Customer customer, @RequestHeader("Idempotency-Key") String key,
      @RequestBody Confirm body) {
    return refunds.confirm(customer, body.quoteId(), body.nonce(), key);
  }

  @GetMapping("/api/refunds/{id}")
  RefundView get(@AuthenticationPrincipal Customer customer, @PathVariable String id) {
    return views.find(customer.id(), id).orElseThrow(ApiException::notFound);
  }

  @PostMapping("/api/refunds/{id}/withdraw")
  RefundView withdraw(@AuthenticationPrincipal Customer customer, @PathVariable String id) {
    return refunds.withdraw(customer, id);
  }

  @GetMapping("/api/staff/tickets")
  List<TicketView> tickets(@AuthenticationPrincipal Staff staff) {
    return approvals.assignedTo(staff);
  }

  @PostMapping("/api/staff/tickets/{id}/vote")
  void vote(@AuthenticationPrincipal Staff staff, @PathVariable String id, @RequestBody Vote body) {
    if (body.decision() == null || !List.of("APPROVE", "REJECT").contains(body.decision()) || body.version() == null
        || body.digest() == null || body.code() == null) {
      throw ApiException.badRequest("MISSING_FIELD", "Fill in every field");
    }
    approvals.vote(staff, id, body.decision().equals("APPROVE"), body.version(), body.digest(), body.code());
  }
}
