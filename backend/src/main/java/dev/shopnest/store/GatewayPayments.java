package dev.shopnest.store;

import dev.shopnest.common.ApiException;
import dev.shopnest.common.Http;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Takes payments at checkout. Its key cannot refund: the gateway rejects it on that route. */
@Component
@Profile("api")
public class GatewayPayments {
  private final RestClient http;
  private final String captureKey;
  private final String simulationKey;

  GatewayPayments(
      @Value("${shopnest.gateway-url}") String url,
      @Value("${shopnest.gateway-capture-key}") String captureKey,
      @Value("${shopnest.gateway-simulation-key}") String simulationKey) {
    this.http = Http.client(url, Duration.ofSeconds(5));
    this.captureKey = captureKey;
    this.simulationKey = simulationKey;
  }

  private record Payment(String id, String merchantRef, long amountPaise) {}

  record Simulation(String mode) {}

  /** Safe to repeat: the order id is the provider's idempotency reference. */
  String capture(String orderId, long amountPaise) {
    try {
      Payment payment =
          http.post().uri("/v1/payments").header("X-Api-Key", captureKey)
              .body(Map.of("merchantRef", orderId, "amountPaise", amountPaise, "currency", "INR"))
              .retrieve().body(Payment.class);
      if (payment == null || payment.amountPaise() != amountPaise || !orderId.equals(payment.merchantRef())) {
        throw unavailable();
      }
      return payment.id();
    } catch (RestClientException e) {
      throw unavailable();
    }
  }

  String simulation() {
    try {
      return http.get().uri("/simulation").header("X-Api-Key", simulationKey).retrieve().body(Simulation.class).mode();
    } catch (RestClientException e) {
      throw unavailable();
    }
  }

  void simulate(String mode) {
    try {
      http.post().uri("/simulation").header("X-Api-Key", simulationKey).body(Map.of("mode", mode)).retrieve().toBodilessEntity();
    } catch (RestClientException e) {
      throw unavailable();
    }
  }

  private static ApiException unavailable() {
    return new ApiException(HttpStatus.BAD_GATEWAY, "PAYMENT_UNAVAILABLE",
        "We couldn't reach the payment provider. Your order is saved, so you can try paying again");
  }
}
