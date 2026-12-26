package dev.shopnest.common;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/** Integer paise only. There is no floating point anywhere in the money path. */
public final class Money {
  private static final Pattern RUPEES = Pattern.compile("[0-9]{1,9}(\\.[0-9]{1,2})?");

  private Money() {}

  /** Parses "540", "540.5" or "540.50". Rejects signs, commas, exponents, spaces and zero. */
  public static long parseRupees(String text) {
    if (text == null || !RUPEES.matcher(text).matches()) {
      throw ApiException.badRequest("INVALID_AMOUNT", "Enter an amount like 540 or 540.50");
    }
    int dot = text.indexOf('.');
    String rupees = dot < 0 ? text : text.substring(0, dot);
    String fraction = dot < 0 ? "" : text.substring(dot + 1);
    long paise = Long.parseLong(rupees) * 100 + Long.parseLong((fraction + "00").substring(0, 2));
    if (paise == 0) {
      throw ApiException.badRequest("INVALID_AMOUNT", "Enter an amount above zero");
    }
    return paise;
  }

  /** Formats with Indian digit grouping: 1234567 paise is ₹12,345.67. */
  public static String format(long paise) {
    String rupees = Long.toString(paise / 100);
    StringBuilder out = new StringBuilder(rupees);
    for (int i = rupees.length() - 3; i > 0; i -= 2) {
      out.insert(i, ',');
    }
    long rest = paise % 100;
    return "₹" + out + (rest == 0 ? "" : String.format(".%02d", rest));
  }

  /**
   * Splits {@code total} in proportion to {@code weights}, flooring each share and handing the
   * leftover paise to the largest remainders (earlier index wins ties). Always sums to total.
   */
  public static List<Long> allocate(long total, List<Long> weights) {
    BigInteger sum = BigInteger.valueOf(weights.stream().mapToLong(Long::longValue).sum());
    List<Long> shares = new ArrayList<>();
    List<BigInteger> remainders = new ArrayList<>();
    long given = 0;
    for (long weight : weights) {
      BigInteger[] parts =
          BigInteger.valueOf(total).multiply(BigInteger.valueOf(weight)).divideAndRemainder(sum);
      shares.add(parts[0].longValueExact());
      remainders.add(parts[1]);
      given += parts[0].longValueExact();
    }
    Comparator<Integer> byRemainder = Comparator.comparing(remainders::get);
    IntStream.range(0, weights.size())
        .boxed()
        .sorted(byRemainder.reversed().thenComparing(Comparator.naturalOrder()))
        .limit(total - given)
        .forEach(i -> shares.set(i, shares.get(i) + 1));
    return shares;
  }
}
