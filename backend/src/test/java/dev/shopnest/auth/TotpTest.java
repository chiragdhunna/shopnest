package dev.shopnest.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HexFormat;
import org.junit.jupiter.api.Test;

class TotpTest {
  // The shared secret and vectors published in RFC 6238, appendix B (last six digits).
  private static final String SECRET = HexFormat.of().formatHex("12345678901234567890".getBytes());

  @Test
  void matchesTheRfcVectors() {
    assertThat(Totp.code(SECRET, 59 / 30)).isEqualTo("287082");
    assertThat(Totp.code(SECRET, 1111111109L / 30)).isEqualTo("081804");
    assertThat(Totp.code(SECRET, 20000000000L / 30)).isEqualTo("353130");
  }

  @Test
  void acceptsThePreviousStepAndNothingOlder() {
    long now = 1111111109L;
    assertThat(Totp.matchingStep(SECRET, Totp.code(SECRET, now / 30 - 1), now)).hasValue(now / 30 - 1);
    assertThat(Totp.matchingStep(SECRET, Totp.code(SECRET, now / 30 - 2), now)).isEmpty();
    assertThat(Totp.matchingStep(SECRET, null, now)).isEmpty();
  }
}
