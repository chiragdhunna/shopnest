package dev.shopnest.chat;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Every sentence the assistant can say. No model output is ever shown to a customer. */
@Component
@Profile("api")
class Templates {
  private final Map<String, Map<String, String>> messages;

  Templates() throws IOException {
    try (InputStream in = new ClassPathResource("chat/messages.json").getInputStream()) {
      messages = JsonMapper.builder().build().readValue(in, new TypeReference<Map<String, Map<String, String>>>() {});
    }
  }

  String say(String key, String language, String... values) {
    String text = messages.get(key).get(language);
    for (int i = 0; i < values.length; i++) {
      text = text.replace("{" + i + "}", values[i]);
    }
    return text;
  }
}
