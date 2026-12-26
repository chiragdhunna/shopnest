package dev.shopnest.auth;

import dev.shopnest.common.Hashes;
import java.nio.ByteBuffer;
import java.util.HexFormat;
import java.util.OptionalLong;

/** RFC 6238 one-time codes: SHA-1, 30 second steps, 6 digits. Secrets are hex. */
public final class Totp {
  private Totp() {}

  public static String code(String secretHex, long step) {
    byte[] mac =
        Hashes.hmac(
            "HmacSHA1", HexFormat.of().parseHex(secretHex), ByteBuffer.allocate(8).putLong(step).array());
    int offset = mac[mac.length - 1] & 0xf;
    int value = ByteBuffer.wrap(mac, offset, 4).getInt() & 0x7fffffff;
    return String.format("%06d", value % 1_000_000);
  }

  /** Accepts the current and the previous step, and returns which one matched. */
  public static OptionalLong matchingStep(String secretHex, String code, long epochSeconds) {
    long now = epochSeconds / 30;
    for (long step = now; step >= now - 1; step--) {
      if (Hashes.same(code(secretHex, step), code)) {
        return OptionalLong.of(step);
      }
    }
    return OptionalLong.empty();
  }
}
