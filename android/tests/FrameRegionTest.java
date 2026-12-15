package app.smartramka;

import java.time.Instant;
import org.json.JSONObject;

public final class FrameRegionTest {
  public static void main(String[] args) throws Exception {
    long now = Instant.parse("2026-07-14T08:00:00Z").toEpochMilli();
    FrameRegion.current = FrameRegion.fromSettings(new JSONObject("{revision:42}"));
    if (FrameRegion.current.english || new NightBrightness(now).level() < .5f) throw new AssertionError();
    FrameRegion existing = FrameRegion.fromSettings(new JSONObject(
        "{revision:42,weatherLocation:{timezone:'Europe/Warsaw',latitude:51.1,longitude:17.03}}"));
    if (existing.english || existing.latitude != 51.1 || existing.longitude != 17.03) throw new AssertionError();
    FrameRegion region = FrameRegion.fromSettings(new JSONObject(
        "{household:{language:'en', shortcuts:['Lunch','Laundry','Dishes','Hello']},"
        + "weatherLocation:{timezone:'America/New_York',latitude:40.71,longitude:-74}}"));
    FrameRegion.current = new FrameRegion(new JSONObject(region.json));
    if (!FrameRegion.current.english || !FrameRegion.current.shortcut(3, "").equals("Hello")
        || !new NightHours(0, 420, FrameRegion.current.zone).asleep(now)
        || new NightBrightness(now).level() > .03f) throw new AssertionError();
    FrameRegion fresh = FrameRegion.fromSettings(new JSONObject("{revision:0}"));
    boolean expectEnglish = !"pl".equals(java.util.Locale.getDefault().getLanguage());
    if (fresh.english != expectEnglish) throw new AssertionError();
    System.out.println("Default language, regional settings, offline shortcuts and solar brightness passed");
  }
}
