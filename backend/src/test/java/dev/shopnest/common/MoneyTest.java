package dev.shopnest.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class MoneyTest {
  @ParameterizedTest
  @CsvSource({"540,54000", "540.5,54050", "540.05,54005", "0.01,1", "5000.01,500001", "999999999.99,99999999999"})
  void parsesPlainRupees(String text, long paise) {
    assertThat(Money.parseRupees(text)).isEqualTo(paise);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "0", "0.00", "-1", "+1", "1e4", "1,000", " 5", "5 ", "5.001", ".5", "5.", "₹5", "NaN", "0x10", "५००", "1234567890"})
  void refusesEverythingElse(String text) {
    assertThatThrownBy(() -> Money.parseRupees(text)).isInstanceOf(ApiException.class);
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', value = {"1|₹0.01", "54000|₹540", "1800000|₹18,000", "1234567890|₹1,23,45,678.90"})
  void formatsWithIndianGrouping(long paise, String text) {
    assertThat(Money.format(paise)).isEqualTo(text);
  }

  @Test
  void splitsACouponByLargestRemainder() {
    assertThat(Money.allocate(100, List.of(500L, 500L, 500L))).containsExactly(34L, 33L, 33L);
    assertThat(Money.allocate(20_000, List.of(100_000L, 60_000L, 40_000L))).containsExactly(10_000L, 6_000L, 4_000L);
  }

  @Test
  void neverCreatesOrLosesAPaisa() {
    Random random = new Random(7);
    for (int i = 0; i < 5_000; i++) {
      List<Long> prices = random.longs(1 + random.nextInt(8), 1, 5_000_000).boxed().toList();
      long total = random.nextLong(prices.stream().mapToLong(Long::longValue).sum());
      List<Long> shares = Money.allocate(total, prices);
      assertThat(shares.stream().mapToLong(Long::longValue).sum()).isEqualTo(total);
      for (int j = 0; j < shares.size(); j++) {
        assertThat(shares.get(j)).isBetween(0L, prices.get(j));
      }
    }
  }
}
