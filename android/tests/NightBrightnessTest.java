package app.smartramka;

import java.time.LocalDate;
import java.time.ZoneId;

public final class NightBrightnessTest {
  private static final ZoneId WARSAW = ZoneId.of("Europe/Warsaw");

  private static NightBrightness at(LocalDate date, int minute) {
    return new NightBrightness(date.atStartOfDay().plusMinutes(minute).atZone(WARSAW).toInstant().toEpochMilli());
  }

  public static void main(String[] args) {
    LocalDate winter = LocalDate.of(2026, 12, 14);
    LocalDate summer = LocalDate.of(2026, 6, 21);
    if (at(winter, 420).level() != .02f || at(summer, 420).level() != .60f
        || at(winter, 1200).level() != .18f || at(winter, 1320).level() >= .18f)
      throw new AssertionError("Unexpected seasonal brightness");

    for (LocalDate day = LocalDate.of(2026, 1, 1); day.getYear() == 2026; day = day.plusDays(1)) {
      NightBrightness sun = at(day, 720);
      float previous = .02f;
      for (int minute = 0; minute < 1440; minute++) {
        NightBrightness current = at(day, minute);
        float value = current.level();
        if (!(value >= .02f && value <= .60f) || Math.abs(value - previous) > .022f
            || ((minute < sun.sunrise || minute >= 1380) && value != .02f)
            || (minute >= sun.sunrise + 60 && minute <= sun.sunset && value != .60f)
            || (minute <= sun.sunset ? value < previous : value > previous))
          throw new AssertionError(day + " minute " + minute + " level " + value);
        previous = value;
      }
    }
    System.out.println("Full-year brightness, sunrise, dusk and night passed");
  }
}
