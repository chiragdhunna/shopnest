package dev.shopnest.store;

import dev.shopnest.common.ApiException;
import dev.shopnest.common.Hashes;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/** Stores verified provider events. It cannot change a refund: the worker looks up the truth. */
@RestController
@Profile("api")
class WebhookController {
  private final JdbcClient db;
  private final JsonMapper json;
  private final String secret;

  WebhookController(JdbcClient db, JsonMapper json, @Value("${shopnest.webhook-secret}") String secret) {
    this.db = db;
    this.json = json;
    this.secret = secret;
  }

  private record Event(String eventId, String merchantRef) {}

  @PostMapping("/webhooks/gateway")
  void receive(@RequestHeader(name = "X-Signature", required = false) String signature, @RequestBody String raw) {
    // Verify the exact bytes first. Nothing unverified is ever parsed.
    if (secret.isBlank() || !Hashes.same(Hashes.hmacSha256(secret, raw), signature)) {
      throw new ApiException(HttpStatus.UNAUTHORIZED, "BAD_SIGNATURE", "Signature does not match");
    }
    Event event = json.readValue(raw, Event.class);
    db.sql("INSERT INTO provider_event (event_id, merchant_ref) VALUES (?, ?) ON CONFLICT DO NOTHING")
        .params(event.eventId(), event.merchantRef()).update();
  }
}
