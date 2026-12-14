package app.smartramka;
import java.time.Instant;
public final class NightHoursTest {
 static long t(String value) { return Instant.parse(value).toEpochMilli(); }
 static void check(boolean ok) { if (!ok) throw new AssertionError(); }
 public static void main(String[] args) {
  NightHours hours=new NightHours(0,420);
  check(!hours.asleep(t("1970-01-01T00:00:00Z")));
  check(!hours.asleep(t("2025-12-31T23:59:59.999Z")));
  check(hours.asleep(t("2026-10-18T00:00:00Z")));
  check(!hours.asleep(t("2026-10-15T21:59:59Z")));
  check(hours.asleep(t("2026-10-15T22:00:00Z")));
  check(hours.asleep(t("2026-10-16T04:59:59Z")));
  check(!hours.asleep(t("2026-10-16T05:00:00Z")));
  check(hours.nextBoundary(t("2026-10-16T05:00:00Z"))==t("2026-10-16T22:00:00Z"));
  check(hours.nextBoundary(t("2026-03-28T23:00:00Z"))==t("2026-03-29T05:00:00Z"));
  check(hours.nextBoundary(t("2026-10-24T22:00:00Z"))==t("2026-10-25T06:00:00Z"));
  NightHours wrap=new NightHours(1439,2);
  check(wrap.asleep(t("2026-10-15T22:01:00Z")));
  check(!wrap.asleep(t("2026-10-15T22:02:00Z")));
  System.out.println("12 night boundary/DST/boot clock assertions passed");
 }
}
