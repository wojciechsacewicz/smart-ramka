package app.smartramka;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class FrameModels {
  private FrameModels() {}

  static final class WeatherLocation {
    static final WeatherLocation DEFAULT = new WeatherLocation("Warsaw", 52.2297, 21.0122, "Europe/Warsaw");

    final String label;
    final String city;
    final double latitude;
    final double longitude;
    final String timezone;

    WeatherLocation(String label, double latitude, double longitude, String timezone) {
      String cleanLabel = label == null || label.trim().isEmpty() ? "Warsaw" : label.trim();
      int comma = cleanLabel.indexOf(',');
      this.label = cleanLabel;
      this.city = comma > 0 ? cleanLabel.substring(0, comma).trim() : cleanLabel;
      this.latitude = latitude;
      this.longitude = longitude;
      this.timezone = timezone == null || timezone.trim().isEmpty() ? "Europe/Warsaw" : timezone.trim();
    }

    static WeatherLocation fromJson(JSONObject obj) {
      if (obj == null) return DEFAULT;
      double lat = obj.optDouble("latitude", Double.NaN);
      double lon = obj.optDouble("longitude", Double.NaN);
      if (Double.isNaN(lat) || Double.isInfinite(lat) || lat < -90 || lat > 90
          || Double.isNaN(lon) || Double.isInfinite(lon) || lon < -180 || lon > 180) {
        return DEFAULT;
      }
      String tz = obj.optString("timezone", "Europe/Warsaw");
      if (tz.isEmpty() || (!"GMT".equals(tz) && "GMT".equals(TimeZone.getTimeZone(tz).getID()))) {
        tz = "Europe/Warsaw";
      }
      String label = obj.optString("label", "");
      if (label.trim().isEmpty()) {
        int slash = tz.lastIndexOf('/');
        label = slash >= 0 && slash + 1 < tz.length() ? tz.substring(slash + 1).replace('_', ' ') : "Warsaw";
      }
      return new WeatherLocation(label, lat, lon, tz);
    }

    JSONObject toJson() throws JSONException {
      return new JSONObject()
          .put("label", label)
          .put("latitude", latitude)
          .put("longitude", longitude)
          .put("timezone", timezone);
    }

    boolean samePlace(WeatherLocation other) {
      if (other == null) return false;
      return timezone.equals(other.timezone)
          && city.equals(other.city)
          && Math.abs(latitude - other.latitude) < 0.005
          && Math.abs(longitude - other.longitude) < 0.005;
    }
  }

  static final class WeatherHour {
    final String localTime, date, degrees, chance;
    final boolean daylight;
    final int code;
    final double temperature;
    final double precipProb;

    WeatherHour(String localTime, String date, boolean daylight, int code, double temperature, double precipProb) {
      this.date = date;
      this.degrees = formatTemp(temperature);
      this.chance = precipProb >= 30 ? Math.round(precipProb) + "%" : "";
      this.localTime = localTime;
      this.daylight = daylight;
      this.code = code;
      this.temperature = temperature;
      this.precipProb = precipProb;
    }
  }

  static final class WeatherDay {
    final String date, sunrise, sunset;
    final long rise, set;
    final List<WeatherHour> hours = new ArrayList<>();
    final int code;
    final double high;
    final double low;
    final double precipProb;

    WeatherDay(String date, int code, double high, double low, double precipProb,
        long rise, long set, SimpleDateFormat clock) {
      this.rise = rise;
      this.set = set;
      this.sunrise = rise > 0 ? clock.format(new Date(rise)) : "";
      this.sunset = set > 0 ? clock.format(new Date(set)) : "";
      this.date = date;
      this.code = code;
      this.high = high;
      this.low = low;
      this.precipProb = precipProb;
    }
  }

  static final class WeatherData {
    final long updatedAt;
    final boolean stale;
    final String city;
    final String timezone;
    final double latitude;
    final double longitude;
    final int currentCode;
    final boolean currentIsDay;
    final double currentTemp;
    final double feelsLike;
    final double windKmh;
    final List<WeatherHour> hourly;
    final List<WeatherDay> daily;

    WeatherData(long updatedAt, boolean stale, String city, String timezone, double latitude, double longitude,
        int currentCode, boolean currentIsDay, double currentTemp, double feelsLike, double windKmh,
        List<WeatherHour> hourly, List<WeatherDay> daily) {
      this.updatedAt = updatedAt;
      this.stale = stale;
      this.city = city;
      this.timezone = timezone;
      this.latitude = latitude;
      this.longitude = longitude;
      this.currentCode = currentCode;
      this.currentIsDay = currentIsDay;
      this.currentTemp = currentTemp;
      this.feelsLike = feelsLike;
      this.windKmh = windKmh;
      this.hourly = hourly;
      this.daily = daily;
    }

    boolean fresh(long now) {
      return !stale && now >= updatedAt && now - updatedAt < 15 * 60_000L
          && updatedAt / 3_600_000L == now / 3_600_000L;
    }

    boolean expired(long now) {
      return now - updatedAt > 86_400_000L;
    }

    boolean matchesLocation(WeatherLocation expected) {
      if (expected == null) return true;
      if (!expected.timezone.equals(timezone)) return false;
      if (!city.equals(expected.city)) return false;
      if (!Double.isNaN(latitude) && !Double.isNaN(longitude)) {
        return Math.abs(latitude - expected.latitude) < 0.01
            && Math.abs(longitude - expected.longitude) < 0.01;
      }
      return true;
    }
  }

  static final class FrameNote {
    final String text;
    final String drawingDataUrl;
    final String expiresAt;
    final long expiry;

    FrameNote(String text, String drawingDataUrl, String expiresAt) {
      this.text = text;
      this.drawingDataUrl = drawingDataUrl;
      this.expiresAt = expiresAt;
      this.expiry = parseIsoMillis(expiresAt);
    }

    JSONObject toJson() throws JSONException {
      JSONObject note = new JSONObject();
      if (text != null && !text.isEmpty()) note.put("text", text);
      if (drawingDataUrl != null && !drawingDataUrl.isEmpty()) note.put("drawing", drawingDataUrl);
      return note.put("expiresAt", expiresAt == null ? JSONObject.NULL : expiresAt);
    }

    boolean isExpired() {
      return expiry > 0 && expiry <= System.currentTimeMillis();
    }
  }

  static final class SettingsData {
    final int revision;
    final JSONObject rawDisplay;
    final FrameRegion region;
    final WeatherLocation weatherLocation;
    final boolean needsSetup;
    final boolean centerClock;
    final boolean showDate;
    final String winterTheme;
    final List<String> photoIds;
    final long intervalMs;
    final boolean fitContain;
    final FrameNote note;
    final boolean legacyPhotoFallback;
    final boolean preserveLegacySleepPrefs;

    SettingsData(int revision, JSONObject rawDisplay, FrameRegion region, WeatherLocation weatherLocation,
        boolean needsSetup, boolean centerClock, boolean showDate, String winterTheme,
        List<String> photoIds, long intervalMs, boolean fitContain, FrameNote note,
        boolean legacyPhotoFallback, boolean preserveLegacySleepPrefs) {
      this.revision = revision;
      this.rawDisplay = rawDisplay;
      this.region = region;
      this.weatherLocation = weatherLocation;
      this.needsSetup = needsSetup;
      this.centerClock = centerClock;
      this.showDate = showDate;
      this.winterTheme = winterTheme;
      this.photoIds = Collections.unmodifiableList(new ArrayList<>(photoIds));
      this.intervalMs = intervalMs;
      this.fitContain = fitContain;
      this.note = note;
      this.legacyPhotoFallback = legacyPhotoFallback;
      this.preserveLegacySleepPrefs = preserveLegacySleepPrefs;
    }
  }

  static SettingsData parseSettings(JSONObject root) throws JSONException {
    int rev = root.optInt("revision", 0);
    JSONObject display = root.optJSONObject("display");
    if (display == null) display = new JSONObject();
    FrameRegion region = FrameRegion.fromSettings(root);
    WeatherLocation location = WeatherLocation.fromJson(root.optJSONObject("weatherLocation"));
    boolean hasHousehold = root.optJSONObject("household") != null;

    ParsedDisplay parsed = parseDisplay(display);
    boolean needsSetup = root.has("needsSetup")
        ? root.optBoolean("needsSetup")
        : (!hasHousehold && parsed.photoIds.isEmpty());

    return new SettingsData(rev, display, region, location, needsSetup,
        parsed.centerClock, parsed.showDate, parsed.winterTheme,
        parsed.photoIds, parsed.intervalMs, parsed.fitContain, parsed.note,
        false, false);
  }

  static SettingsData mergeLegacyTransition(SettingsData local, String legacyRegionJson,
      String legacyDisplayJson, WeatherLocation legacyWeatherLocation, List<String> existingLegacyPhotoIds) {
    if (local.revision > 0 || !local.needsSetup || !local.photoIds.isEmpty()) {
      return local;
    }
    boolean hasLegacyRegion = legacyRegionJson != null && !legacyRegionJson.trim().isEmpty()
        && !"{}".equals(legacyRegionJson.trim());
    boolean hasLegacyDisplay = legacyDisplayJson != null && !legacyDisplayJson.trim().isEmpty();
    boolean hasLegacyLocation = legacyWeatherLocation != null;
    if (!hasLegacyRegion && !hasLegacyDisplay && !hasLegacyLocation) {
      return local;
    }

    FrameRegion region = local.region;
    if (hasLegacyRegion) {
      try {
        region = new FrameRegion(new JSONObject(legacyRegionJson));
      } catch (JSONException ignored) {
        hasLegacyRegion = false;
      }
    }

    WeatherLocation location = local.weatherLocation;
    if (hasLegacyLocation) {
      location = legacyWeatherLocation;
    } else if (hasLegacyRegion) {
      try {
        JSONObject regObj = new JSONObject(legacyRegionJson);
        if (regObj.has("timezone") && regObj.has("latitude") && regObj.has("longitude")) {
          location = WeatherLocation.fromJson(regObj);
        }
      } catch (JSONException ignored) {}
    }

    boolean centerClock = local.centerClock;
    boolean showDate = local.showDate;
    String winterTheme = local.winterTheme;
    long intervalMs = local.intervalMs;
    boolean fitContain = local.fitContain;
    List<String> photoIds = new ArrayList<>();
    if (hasLegacyDisplay) {
      try {
        ParsedDisplay legacyParsed = parseDisplay(new JSONObject(legacyDisplayJson));
        centerClock = legacyParsed.centerClock;
        showDate = legacyParsed.showDate;
        winterTheme = legacyParsed.winterTheme;
        intervalMs = legacyParsed.intervalMs;
        fitContain = legacyParsed.fitContain;
        if (existingLegacyPhotoIds != null && !existingLegacyPhotoIds.isEmpty()) {
          Set<String> available = new HashSet<>(existingLegacyPhotoIds);
          for (String id : legacyParsed.photoIds) {
            if (available.contains(id)) photoIds.add(id);
          }
        }
      } catch (JSONException ignored) {
        hasLegacyDisplay = false;
      }
    }

    boolean legacyPhotos = !photoIds.isEmpty();
    boolean preserveSleep = hasLegacyDisplay || hasLegacyRegion;
    return new SettingsData(local.revision, local.rawDisplay, region, location,
        true, centerClock, showDate, winterTheme, photoIds, intervalMs, fitContain,
        local.note, legacyPhotos, preserveSleep);
  }

  static JSONObject withNotePatch(JSONObject currentRoot, FrameNote nextNote) throws JSONException {
    int expectedRevision = currentRoot.getInt("revision");
    JSONObject display = currentRoot.getJSONObject("display");
    JSONObject displayCopy = new JSONObject(display.toString());
    JSONObject ss = displayCopy.optJSONObject("screensaver");
    if (ss == null) {
      ss = new JSONObject();
      displayCopy.put("screensaver", ss);
    }
    ss.put("note", nextNote == null ? JSONObject.NULL : nextNote.toJson());
    return new JSONObject()
        .put("expectedRevision", expectedRevision)
        .put("display", displayCopy);
  }

  private static final class ParsedDisplay {
    boolean centerClock;
    boolean showDate = true;
    String winterTheme = "auto";
    final List<String> photoIds = new ArrayList<>();
    long intervalMs = 3L * 60 * 60 * 1000;
    boolean fitContain;
    FrameNote note;
  }

  private static ParsedDisplay parseDisplay(JSONObject display) {
    ParsedDisplay out = new ParsedDisplay();
    JSONObject ss = display.optJSONObject("screensaver");
    if (ss == null) return out;
    out.winterTheme = ss.optString("winterTheme", "auto");
    JSONObject clk = ss.optJSONObject("clock");
    if (clk != null) {
      out.showDate = clk.optBoolean("showDate", true);
      double x = clk.optDouble("x", 10);
      double y = clk.optDouble("y", 80);
      double scale = clk.optDouble("scale", 1.0);
      out.centerClock = Math.abs(x - 50) < 10 && Math.abs(y - 50) < 10 && scale >= 1.2;
    }
    JSONObject bg = ss.optJSONObject("background");
    if (bg != null) {
      String kind = bg.optString("kind", "");
      if ("image".equals(kind)) {
        String id = bg.optString("assetId", "");
        if (validAssetId(id)) out.photoIds.add(id);
      } else if ("slideshow".equals(kind)) {
        JSONArray arr = bg.optJSONArray("assetIds");
        if (arr != null) {
          for (int i = 0; i < arr.length(); i++) {
            String id = arr.optString(i, "");
            if (validAssetId(id)) out.photoIds.add(id);
          }
        }
        out.intervalMs = Math.max(5_000L, bg.optLong("intervalSeconds", 10800) * 1000L);
        out.fitContain = "contain".equals(bg.optString("fit", "cover"));
      }
    }
    JSONObject n = ss.optJSONObject("note");
    if (n != null) {
      String text = n.isNull("text") ? null : n.optString("text", null);
      String drawing = n.isNull("drawing") ? null : n.optString("drawing", null);
      String exp = n.isNull("expiresAt") ? null : n.optString("expiresAt", null);
      if ((text != null && !text.isEmpty()) || (drawing != null && !drawing.isEmpty())) {
        FrameNote candidate = new FrameNote(text, drawing, exp);
        if (!candidate.isExpired()) out.note = candidate;
      }
    }
    return out;
  }

  static boolean validAssetId(String id) {
    return id != null && id.matches("[A-Za-z0-9_-]{4,128}");
  }

  static boolean isWinterSeason(String setting, long nowMs) {
    if ("on".equals(setting)) return true;
    if ("off".equals(setting)) return false;
    Calendar cal = Calendar.getInstance(FrameRegion.current.zone);
    cal.setTimeInMillis(nowMs);
    int m = cal.get(Calendar.MONTH) + 1;
    int d = cal.get(Calendar.DAY_OF_MONTH);
    return (m == 11 && d >= 15) || m == 12 || (m == 1 && d <= 15);
  }

  static String weatherLabel(int code, boolean isDay) {
    if (code == 0) return isDay ? FrameRegion.text("Bezchmurnie", "Clear") : FrameRegion.text("Pogodnie", "Clear");
    if (code == 1) return FrameRegion.text("Przeważnie pogodnie", "Mostly clear");
    if (code == 2) return FrameRegion.text("Częściowe zachmurzenie", "Partly cloudy");
    if (code == 3) return FrameRegion.text("Pochmurno", "Cloudy");
    if (code == 45 || code == 48) return FrameRegion.text("Mgła", "Fog");
    if (code == 56 || code == 57) return FrameRegion.text("Marznąca mżawka", "Freezing drizzle");
    if (code == 66 || code == 67) return FrameRegion.text("Marznący deszcz", "Freezing rain");
    if (code == 96 || code == 99) return FrameRegion.text("Burza z gradem", "Thunderstorm with hail");
    if (code >= 51 && code <= 57) return FrameRegion.text("Mżawka", "Drizzle");
    if (code >= 61 && code <= 67) return FrameRegion.text("Deszcz", "Rain");
    if (code >= 71 && code <= 77) return FrameRegion.text("Śnieg", "Snow");
    if (code >= 80 && code <= 82) return FrameRegion.text("Przelotny deszcz", "Showers");
    if (code == 85 || code == 86) return FrameRegion.text("Opady śniegu", "Snow showers");
    if (code >= 95) return FrameRegion.text("Burza", "Thunderstorm");
    return FrameRegion.text("Pochmurno", "Cloudy");
  }

  static String detectIceRisk(WeatherData w) {
    if (w == null) return null;
    if (w.currentTemp <= 2.5) {
      boolean wet = w.currentCode >= 51;
      if (!wet) {
        for (int i = 0; i < Math.min(4, w.hourly.size()); i++) {
          if (w.hourly.get(i).precipProb >= 35 || w.hourly.get(i).code >= 51) {
            wet = true;
            break;
          }
        }
      }
      if (wet || w.currentTemp <= 0.5) {
        return w.currentTemp <= 0.0
            ? FrameRegion.text("Uwaga: ślisko / gołoledź", "Icy conditions")
            : FrameRegion.text("Uwaga: możliwa gołoledź", "Possible ice");
      }
    }
    return null;
  }

  static String rainSummary(WeatherData w) {
    if (w == null) return FrameRegion.text("Bez opadów", "No rain");
    for (int i = 0; i < Math.min(8, w.hourly.size()); i++) {
      WeatherHour h = w.hourly.get(i);
      if (h.precipProb >= 40) {
        return String.format(Locale.US,
            FrameRegion.text("Możliwe opady ok. %s (%d%%)", "Rain possible around %s (%d%%)"),
            h.localTime, Math.round(h.precipProb));
      }
    }
    return FrameRegion.text("Bez opadów", "No rain");
  }

  static String formatTemp(double t) {
    return Math.round(t) + "°";
  }

  static String formatIsoMillis(long millis) {
    SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
    iso.setTimeZone(TimeZone.getTimeZone("UTC"));
    return iso.format(new Date(millis));
  }

  static long parseIsoMillis(String iso) {
    if (iso == null || iso.length() < 19) return 0;
    try {
      int y = Integer.parseInt(iso.substring(0, 4));
      int m = Integer.parseInt(iso.substring(5, 7)) - 1;
      int d = Integer.parseInt(iso.substring(8, 10));
      int hh = Integer.parseInt(iso.substring(11, 13));
      int mm = Integer.parseInt(iso.substring(14, 16));
      int ss = Integer.parseInt(iso.substring(17, 19));
      Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
      c.clear();
      c.set(y, m, d, hh, mm, ss);
      c.set(Calendar.MILLISECOND, 0);
      return c.getTimeInMillis();
    } catch (Exception e) {
      return 0;
    }
  }
}
