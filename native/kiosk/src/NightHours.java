package app.smartramka;

import java.util.Calendar;
import java.util.TimeZone;

final class NightHours {
  private final int start, end;
  private static final long EARLIEST_VALID_CLOCK_MILLIS = 1767225600000L;
  private final TimeZone zone;

  NightHours(int start, int end) {
    this(start, end, TimeZone.getTimeZone("Europe/Warsaw"));
  }

  NightHours(int start, int end, TimeZone zone) {
    this.zone = zone;
    if (start < 0 || start >= 1440 || end < 0 || end >= 1440 || start == end)
      throw new IllegalArgumentException("Invalid night hours");
    this.start = start;
    this.end = end;
  }

  boolean asleep(long now) {
    if (now < EARLIEST_VALID_CLOCK_MILLIS) return false;
    Calendar local = Calendar.getInstance(zone);
    local.setTimeInMillis(now);
    int minute = local.get(Calendar.HOUR_OF_DAY) * 60 + local.get(Calendar.MINUTE);
    return start < end ? minute >= start && minute < end : minute >= start || minute < end;
  }

  long nextBoundary(long now) {
    long next = Long.MAX_VALUE;
    for (int day = 0; day < 2; day++) {
      for (int minute : new int[] {start, end}) {
        Calendar local = Calendar.getInstance(zone);
        local.setTimeInMillis(now);
        local.add(Calendar.DATE, day);
        local.set(Calendar.HOUR_OF_DAY, minute / 60);
        local.set(Calendar.MINUTE, minute % 60);
        local.set(Calendar.SECOND, 0);
        local.set(Calendar.MILLISECOND, 0);
        long candidate = local.getTimeInMillis();
        if (candidate > now) next = Math.min(next, candidate);
      }
    }
    return next;
  }
}
