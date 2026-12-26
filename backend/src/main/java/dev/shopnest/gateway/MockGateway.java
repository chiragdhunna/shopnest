package dev.shopnest.gateway;

import dev.shopnest.common.ApiException;
import dev.shopnest.common.Hashes;
import dev.shopnest.common.Http;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.json.JsonMapper;

/**
 * A pretend payment provider with its own books. No real money exists here.
 *
 * <p>It can be told to misbehave: LOST_REPLY accepts the refund and then never answers, which is the
 * case the whole refund design is built around.
 */
@RestController
@Profile("gateway")
class MockGateway {
  private static final Logger log = LoggerFactory.getLogger(MockGateway.class);

  record PaymentRequest(String merchantRef, Long amountPaise, String currency) {}

  record Payment(String id, String merchantRef, long amountPaise) {}

  record RefundRequest(String merchantRef, String paymentId, Long amountPaise, String currency) {}

  record Refund(String id, String merchantRef, String paymentId, long amountPaise, String currency, String state) {}

  record Simulation(String mode) {}

  private final JdbcClient db;
  private final TransactionTemplate tx;
  private final JsonMapper json;
  private final String captureKey;
  private final String refundKey;
  private final String readKey;
  private final String simulationKey;
  private final String webhookSecret;
  private final RestClient webhook;

  MockGateway(
      JdbcClient db, TransactionTemplate tx, JsonMapper json,
      @Value("${shopnest.gateway-capture-key}") String captureKey,
      @Value("${shopnest.gateway-refund-key}") String refundKey,
      @Value("${shopnest.gateway-read-key}") String readKey,
      @Value("${shopnest.gateway-simulation-key}") String simulationKey,
      @Value("${shopnest.webhook-secret}") String webhookSecret,
      @Value("${shopnest.webhook-url}") String webhookUrl) {
    this.db = db;
    this.tx = tx;
    this.json = json;
    this.captureKey = captureKey;
    this.refundKey = refundKey;
    this.readKey = readKey;
    this.simulationKey = simulationKey;
    this.webhookSecret = webhookSecret;
    this.webhook = Http.client(webhookUrl, Duration.ofSeconds(3));
  }

  @PostMapping("/v1/payments")
  Payment pay(@RequestHeader("X-Api-Key") String key, @RequestBody PaymentRequest request) {
    allow(key, captureKey);
    requireInr(request.currency());
    db.sql("INSERT INTO gateway.payment (id, merchant_ref, amount_paise) VALUES (?, ?, ?) ON CONFLICT (merchant_ref) DO NOTHING")
        .params("pay_" + Hashes.randomToken().substring(0, 14), request.merchantRef(), request.amountPaise()).update();
    Payment payment = db.sql("SELECT id, merchant_ref, amount_paise FROM gateway.payment WHERE merchant_ref = ?")
        .param(request.merchantRef()).query(Payment.class).single();
    if (payment.amountPaise() != request.amountPaise()) {
      throw ApiException.conflict("REFERENCE_REUSED", "Reference already used for another amount");
    }
    return payment;
  }

  @PostMapping("/v1/refunds")
  Refund refund(@RequestHeader("X-Api-Key") String key, @RequestBody RefundRequest request) throws InterruptedException {
    allow(key, refundKey);
    requireInr(request.currency());
    String mode = mode();
    if (mode.equals("DOWN")) {
      throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DOWN", "Provider unavailable");
    }
    Refund refund = tx.execute(status -> accept(request, mode));
    if (mode.equals("LOST_REPLY")) {
      Thread.sleep(7_000); // Longer than any caller waits. The refund above has already happened.
    }
    return refund;
  }

  private Refund accept(RefundRequest request, String mode) {
    Payment payment =
        db.sql("SELECT id, merchant_ref, amount_paise FROM gateway.payment WHERE id = ? FOR UPDATE").param(request.paymentId())
            .query(Payment.class).optional().orElseThrow(ApiException::notFound);
    Optional<Refund> existing = find(request.merchantRef());
    if (existing.isPresent()) {
      boolean same = existing.get().amountPaise() == request.amountPaise() && existing.get().paymentId().equals(request.paymentId());
      if (!same) {
        throw ApiException.conflict("REFERENCE_REUSED", "Reference already used for another refund");
      }
      return existing.get();
    }
    long already = db.sql("SELECT coalesce(sum(amount_paise), 0) FROM gateway.refund WHERE payment_id = ? AND state <> 'FAILED'")
        .param(payment.id()).query(Long.class).single();
    if (already + request.amountPaise() > payment.amountPaise()) {
      throw ApiException.badRequest("EXCEEDS_PAYMENT", "Refund is larger than what is left on the payment");
    }
    String state = switch (mode) {
      case "PENDING" -> "PENDING";
      case "FAIL" -> "FAILED";
      default -> "SUCCESS";
    };
    db.sql("INSERT INTO gateway.refund (id, merchant_ref, payment_id, amount_paise, state, settle_at)"
            + " VALUES (?, ?, ?, ?, ?, now() + interval '15 seconds')")
        .params("rfnd_" + Hashes.randomToken().substring(0, 14), request.merchantRef(), payment.id(), request.amountPaise(), state)
        .update();
    return find(request.merchantRef()).orElseThrow();
  }

  @GetMapping("/v1/refunds/{merchantRef}")
  Refund inquire(@RequestHeader("X-Api-Key") String key, @PathVariable String merchantRef) {
    allow(key, readKey);
    if (mode().equals("DOWN")) {
      throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DOWN", "Provider unavailable");
    }
    return find(merchantRef).orElseThrow(ApiException::notFound);
  }

  @GetMapping("/simulation")
  Simulation simulation(@RequestHeader("X-Api-Key") String key) {
    allow(key, simulationKey);
    return new Simulation(mode());
  }

  @PostMapping("/simulation")
  Simulation simulate(@RequestHeader("X-Api-Key") String key, @RequestBody Simulation request) {
    allow(key, simulationKey);
    if (!List.of("NORMAL", "LOST_REPLY", "PENDING", "FAIL", "DOWN").contains(String.valueOf(request.mode()))) {
      throw ApiException.badRequest("INVALID_MODE", "Unknown simulation mode");
    }
    db.sql("UPDATE gateway.simulation SET mode = ? WHERE id = 1").param(request.mode()).update();
    return request;
  }

  /** Settles pending refunds after 15 seconds and announces it with a signed webhook. */
  @Scheduled(fixedDelay = 2_000)
  void settle() {
    List<String> settled =
        db.sql("UPDATE gateway.refund SET state = 'SUCCESS' WHERE state = 'PENDING' AND settle_at < now() RETURNING merchant_ref")
            .query(String.class).list();
    for (String ref : settled) {
      String body = json.writeValueAsString(Map.of("eventId", "evt_" + ref, "merchantRef", ref));
      try {
        webhook.post().contentType(MediaType.APPLICATION_JSON)
            .header("X-Signature", Hashes.hmacSha256(webhookSecret, body)).body(body).retrieve().toBodilessEntity();
      } catch (RestClientException e) {
        log.warn("webhook for {} not delivered: {}", ref, e.getClass().getSimpleName());
      }
    }
  }

  private Optional<Refund> find(String merchantRef) {
    return db.sql("SELECT id, merchant_ref, payment_id, amount_paise, 'INR' AS currency, state FROM gateway.refund WHERE merchant_ref = ?")
        .param(merchantRef).query(Refund.class).optional();
  }

  private String mode() {
    return db.sql("SELECT mode FROM gateway.simulation WHERE id = 1").query(String.class).single();
  }

  private static void allow(String given, String expected) {
    if (expected.isBlank() || !Hashes.same(given, expected)) {
      throw new ApiException(HttpStatus.UNAUTHORIZED, "BAD_KEY", "That key cannot do this");
    }
  }

  private static void requireInr(String currency) {
    if (!"INR".equals(currency)) {
      throw ApiException.badRequest("INVALID_CURRENCY", "Only INR is supported");
    }
  }
}
