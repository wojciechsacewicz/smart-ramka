package app.smartramka;

import java.util.Calendar;

final class NightBrightness {

  private static final float NIGHT = .02f, EVENING = .18f, DAY = .60f;

  final double sunrise, sunset;
  private final int minute;

  NightBrightness(long now) {
    FrameRegion region = FrameRegion.current;
    double lat = Math.toRadians(region.latitude);
    Calendar local = Calendar.getInstance(region.zone);
    local.setTimeInMillis(now);
    minute = local.get(Calendar.HOUR_OF_DAY) * 60 + local.get(Calendar.MINUTE);
    local.set(Calendar.HOUR_OF_DAY, 12);
    // NOAA solar equations, evaluated at local noon to use the post-DST offset.
    double g = 2 * Math.PI * (local.get(Calendar.DAY_OF_YEAR) - 1) / local.getActualMaximum(Calendar.DAY_OF_YEAR);
    double correction = 229.18 * (.000075 + .001868 * Math.cos(g) - .032077 * Math.sin(g)
        - .014615 * Math.cos(2*g) - .040849 * Math.sin(2*g));
    double decl = .006918 - .399912 * Math.cos(g) + .070257 * Math.sin(g)
        - .006758 * Math.cos(2*g) + .000907 * Math.sin(2*g)
        - .002697 * Math.cos(3*g) + .00148 * Math.sin(3*g);
    double noon = 720 - 4 * region.longitude - correction + region.zone.getOffset(local.getTimeInMillis()) / 60000.0;
    noon = ((noon % 1440) + 1440) % 1440;
    double cosine = (Math.cos(Math.toRadians(90.833))
        - Math.sin(lat) * Math.sin(decl)) / (Math.cos(lat) * Math.cos(decl));
    double halfDay = 4 * Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, cosine))));
    sunrise = noon - halfDay;
    sunset = noon + halfDay;
  }

  boolean isDay() {
    return minute >= sunrise && minute < sunset;
  }

  float level() {
    if (sunrise == sunset) return NIGHT;
    if (minute < sunrise || minute >= 23 * 60) return NIGHT;
    if (minute < sunrise + 60) return fade(sunrise, sunrise + 60, NIGHT, DAY);
    if (minute <= sunset) return DAY;
    double dusk = Math.min(sunset + 90, 22 * 60);
    if (minute < dusk) return fade(sunset, dusk, DAY, EVENING);
    return fade(Math.max(dusk, 21 * 60), 23 * 60, EVENING, NIGHT);
  }

  private float fade(double start, double end, float from, float to) {
    double t = Math.max(0, Math.min(1, (minute - start) / (end - start)));
    return (float) (from + (to - from) * t * t * (3 - 2 * t));
  }
}
