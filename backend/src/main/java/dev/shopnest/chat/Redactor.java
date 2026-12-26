package dev.shopnest.chat;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pulls order ids out in code and hides personal details before any text reaches a model. */
final class Redactor {
  private static final Pattern ORDER = Pattern.compile("(?i)\\bSN[- ]?([0-9]{5,6})\\b");
  private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");
  private static final Pattern LONG_NUMBER = Pattern.compile("(?<![\\w.])\\+?\\p{Nd}(?:[ -]?\\p{Nd}){7,18}(?!\\w)");
  private static final Pattern CARD_TAIL = Pattern.compile("(?i)\\b(?:x{2,}|\\*{2,})[ -]?\\p{Nd}{4}\\b|\\bending(?: in)? \\p{Nd}{4}\\b");
  private static final Pattern LINK = Pattern.compile("(?i)\\b(?:https?://|www\\.)\\S+");
  private static final Pattern UPI = Pattern.compile("\\b[\\w.-]{2,}@[a-zA-Z]{2,}\\b");

  private Redactor() {}

  record Clean(String text, Set<String> orderIds) {}

  static Clean clean(String text) {
    Set<String> orders = new LinkedHashSet<>();
    Matcher matcher = ORDER.matcher(text);
    while (matcher.find()) {
      orders.add("SN-" + matcher.group(1));
    }
    String masked = ORDER.matcher(text).replaceAll("[ORDER]");
    masked = LINK.matcher(masked).replaceAll("[LINK]");
    masked = EMAIL.matcher(masked).replaceAll("[EMAIL]");
    masked = UPI.matcher(masked).replaceAll("[UPI]");
    masked = CARD_TAIL.matcher(masked).replaceAll("[CARD]");
    masked = LONG_NUMBER.matcher(masked).replaceAll("[NUMBER]");
    return new Clean(masked, orders);
  }
}
