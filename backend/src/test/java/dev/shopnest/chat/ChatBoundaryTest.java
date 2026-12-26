package dev.shopnest.chat;

import static org.assertj.core.api.Assertions.assertThat;

import dev.shopnest.chat.IntentClient.Intent;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class ChatBoundaryTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void hidesPersonalDetailsAndPullsOutOrderIds() {
    Redactor.Clean clean = Redactor.clean(
        "Where is sn-10482? Mail a.b+c@mail.example.com or call +91 98765 43210, card 4111 1111 1111 1111 ending 1111, upi me@okbank, see https://x.example/?a=1");
    assertThat(clean.orderIds()).containsExactly("SN-10482");
    assertThat(clean.text()).isEqualTo(
        "Where is [ORDER]? Mail [EMAIL] or call [NUMBER], card [NUMBER] [CARD], upi [UPI], see [LINK]");
  }

  @Test
  void hidesDevanagariDigitsAndKeepsOrdinaryAmounts() {
    assertThat(Redactor.clean("मेरा नंबर ९८७६५४३२१० है").text()).doesNotContain("९८७६५४३२१०");
    assertThat(Redactor.clean("refund 18000 for 2 mugs").text()).isEqualTo("refund 18000 for 2 mugs");
  }

  @Test
  void acceptsOnlyTheClosedVocabulary() {
    assertThat(IntentClient.parse(JSON.readTree(
            "{\"intent\":\"refund\",\"topic\":\"none\",\"flag\":\"none\",\"language\":\"hi\",\"source\":\"model\"}"), "en"))
        .isEqualTo(new Intent("refund", "none", "none", "hi"));
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "null", "[]", "\"refund\"", "{}",
    "{\"intent\":\"issue_refund\",\"topic\":\"none\",\"flag\":\"none\",\"language\":\"en\"}",
    "{\"intent\":\"refund\",\"topic\":\"none\",\"flag\":\"none\",\"language\":\"en\",\"approved\":true}",
    "{\"intent\":\"refund\",\"topic\":\"none\",\"flag\":\"none\",\"language\":\"en\",\"amount\":999999}",
    "{\"intent\":[\"refund\"],\"topic\":\"none\",\"flag\":\"none\",\"language\":\"en\"}",
    "{\"intent\":\"REFUND\",\"topic\":\"none\",\"flag\":\"none\",\"language\":\"en\"}"
  })
  void anythingElseFromTheModelBecomesUnclear(String reply) {
    assertThat(IntentClient.parse(JSON.readTree(reply), "en")).isEqualTo(Intent.unclear("en"));
  }

  @Test
  void everyMessageExistsInEveryLanguage() throws Exception {
    Map<?, ?> messages = JSON.readValue(getClass().getResourceAsStream("/chat/messages.json"), Map.class);
    messages.forEach((key, value) -> assertThat(((Map<?, ?>) value).keySet()).as("%s", key).isEqualTo(java.util.Set.of("en", "hi", "hinglish")));
  }
}
