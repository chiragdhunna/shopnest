package dev.shopnest.worker;

import dev.shopnest.common.Http;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
@Profile("worker")
class HttpRefundGateway implements RefundGateway {
  private final RestClient http;
  private final String refundKey;
  private final String readKey;

  HttpRefundGateway(
      @Value("${shopnest.gateway-url}") String url,
      @Value("${shopnest.gateway-refund-key}") String refundKey,
      @Value("${shopnest.gateway-read-key}") String readKey) {
    this.http = Http.client(url, Duration.ofSeconds(5));
    this.refundKey = refundKey;
    this.readKey = readKey;
  }

  @Override
  public ProviderRefund send(String merchantRef, String paymentId, long amountPaise) throws Uncertain {
    try {
      return present(
          http.post().uri("/v1/refunds").header("X-Api-Key", refundKey)
              .body(Map.of("merchantRef", merchantRef, "paymentId", paymentId, "amountPaise", amountPaise, "currency", "INR"))
              .retrieve().body(ProviderRefund.class));
    } catch (RestClientException e) {
      // Even a 4xx or 5xx is only a reply, not proof that no money moved.
      throw new Uncertain(e.getClass().getSimpleName());
    }
  }

  @Override
  public Optional<ProviderRefund> inquire(String merchantRef) throws Uncertain {
    try {
      return Optional.of(
          present(http.get().uri("/v1/refunds/{ref}", merchantRef).header("X-Api-Key", readKey).retrieve()
              .body(ProviderRefund.class)));
    } catch (HttpClientErrorException e) {
      if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
        return Optional.empty();
      }
      throw new Uncertain(e.getClass().getSimpleName());
    } catch (RestClientException e) {
      throw new Uncertain(e.getClass().getSimpleName());
    }
  }

  private static ProviderRefund present(ProviderRefund reply) throws Uncertain {
    if (reply == null) {
      throw new Uncertain("empty reply");
    }
    return reply;
  }
}
