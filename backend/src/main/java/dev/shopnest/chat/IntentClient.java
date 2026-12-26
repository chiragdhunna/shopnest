package dev.shopnest.chat;

import dev.shopnest.common.Http;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/**
 * Asks the Python service what a message is about.
 *
 * <p>The answer is treated as hostile: only known words from closed lists get through, and nothing
 * else in the reply is read. A bad, slow or missing answer becomes "unclear", which opens the menu.
 */
@Component
@Profile("api")
class IntentClient {
  private static final Logger log = LoggerFactory.getLogger(IntentClient.class);
  static final Set<String> INTENTS =
      Set.of("status", "policy", "refund", "check_request", "clarify", "handoff", "unsupported");
  static final Set<String> TOPICS = Set.of("returns", "refunds", "digital", "damaged", "shipping", "escalation", "none");
  static final Set<String> FLAGS = Set.of("distress", "abuse", "human", "none");
  static final Set<String> LANGUAGES = Set.of("en", "hi", "hinglish");
  private static final Set<String> KEYS = Set.of("intent", "topic", "flag", "language", "source");

  record Intent(String intent, String topic, String flag, String language) {
    static Intent unclear(String language) {
      return new Intent("clarify", "none", "none", language);
    }
  }

  private final RestClient http;
  private final String token;

  IntentClient(
      @Value("${shopnest.chatbot-url}") String url,
      @Value("${shopnest.chatbot-token}") String token,
      @Value("${shopnest.chatbot-timeout-ms}") long timeoutMs) {
    this.http = Http.client(url, Duration.ofMillis(timeoutMs));
    this.token = token;
  }

  Intent classify(String maskedText, String language) {
    try {
      JsonNode reply =
          http.post().uri("/v1/intent").header("Authorization", "Bearer " + token).body(Map.of("text", maskedText))
              .retrieve().body(JsonNode.class);
      return parse(reply, language);
    } catch (RuntimeException e) {
      log.warn("intent service unavailable: {}", e.getClass().getSimpleName());
      return Intent.unclear(language);
    }
  }

  static Intent parse(JsonNode reply, String language) {
    if (reply == null || !reply.isObject() || !KEYS.containsAll(reply.propertyNames())) {
      return Intent.unclear(language);
    }
    String intent = word(reply, "intent", INTENTS);
    String topic = word(reply, "topic", TOPICS);
    String flag = word(reply, "flag", FLAGS);
    String detected = word(reply, "language", LANGUAGES);
    if (intent == null || topic == null || flag == null || detected == null) {
      return Intent.unclear(language);
    }
    return new Intent(intent, topic, flag, detected);
  }

  private static String word(JsonNode reply, String key, Set<String> allowed) {
    JsonNode value = reply.get(key);
    return value != null && value.isString() && allowed.contains(value.stringValue()) ? value.stringValue() : null;
  }
}
