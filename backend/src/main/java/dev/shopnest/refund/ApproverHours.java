package dev.shopnest.refund;

import java.time.DayOfWeek;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/** Approvers work Monday to Saturday, 09:00 to 21:00 IST. */
public final class ApproverHours {
  public static final ZoneId IST = ZoneId.of("Asia/Kolkata");

  private ApproverHours() {}

  /** Empty (null) when approvers are at work now, otherwise when they next start. */
  public static OffsetDateTime nextOpening(OffsetDateTime now) {
    ZonedDateTime local = now.atZoneSameInstant(IST);
    boolean workday = local.getDayOfWeek() != DayOfWeek.SUNDAY;
    if (workday && local.getHour() >= 9 && local.getHour() < 21) {
      return null;
    }
    ZonedDateTime opening = local.toLocalDate().atTime(9, 0).atZone(IST);
    if (!opening.isAfter(local)) {
      opening = opening.plusDays(1);
    }
    if (opening.getDayOfWeek() == DayOfWeek.SUNDAY) {
      opening = opening.plusDays(1);
    }
    return opening.toOffsetDateTime();
  }
}
