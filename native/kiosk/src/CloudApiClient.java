package app.smartramka;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Direct HTTPS client for Smart Ramka Cloudflare Worker API.
 * Uses the existing provisioned device-key cookie directly (zero WebView/CookieManager overhead).
 */
final class CloudApiClient {
  private static final String TAG = MainActivity.TAG;
  private static final String ORIGIN = DeviceAccess.ORIGIN;

  static final class WeatherHour {
    final String localTime, date, degrees, chance;
    final boolean daylight;
    final int code;
    final double temperature;
    final double precipProb;
    WeatherHour(String localTime, String date, boolean daylight, int code, double temperature, double precipProb) {
      this.date = date;
      degrees = formatTemp(temperature);
      chance = precipProb >= 30 ? Math.round(precipProb) + "%" : "";
      this.localTime = localTime; this.daylight = daylight; this.code = code; this.temperature = temperature; this.precipProb = precipProb;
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
        long rise, long set, java.text.SimpleDateFormat clock) {
      this.rise = rise;
      this.set = set;
      sunrise = rise > 0 ? clock.format(new java.util.Date(rise)) : "";
      sunset = set > 0 ? clock.format(new java.util.Date(set)) : "";
      this.date = date; this.code = code; this.high = high; this.low = low; this.precipProb = precipProb;
    }
  }

  static final class WeatherData {
    final long updatedAt;
    final boolean stale;
    final String city;
    final String timezone;
    final int currentCode;
    final boolean currentIsDay;
    final double currentTemp;
    final double feelsLike;
    final double windKmh;
    final List<WeatherHour> hourly;
    final List<WeatherDay> daily;
    boolean fresh(long now) {
      return !stale && now >= updatedAt && now - updatedAt < 15 * 60_000L
          && updatedAt / 3_600_000L == now / 3_600_000L;
    }

    boolean expired(long now) {
      return now - updatedAt > 86_400_000L;
    }

    WeatherData(long updatedAt, boolean stale, String city, String timezone, int currentCode, boolean currentIsDay,
        double currentTemp, double feelsLike, double windKmh,
        List<WeatherHour> hourly, List<WeatherDay> daily) {
      this.updatedAt = updatedAt; this.stale = stale;
      this.city = city; this.timezone = timezone; this.currentCode = currentCode;
      this.currentIsDay = currentIsDay; this.currentTemp = currentTemp;
      this.feelsLike = feelsLike; this.windKmh = windKmh;
      this.hourly = hourly; this.daily = daily;
    }
  }

  static final class FrameNote {
    final String text;
    final String drawingDataUrl;
    final String expiresAt;
    final long expiry;
    FrameNote(String text, String drawingDataUrl, String expiresAt) {
      this.text = text; this.drawingDataUrl = drawingDataUrl; this.expiresAt = expiresAt; this.expiry = parseIsoMillis(expiresAt);
    }
    JSONObject toJson() throws org.json.JSONException {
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
    FrameRegion region = FrameRegion.current;
    boolean needsSetup;
    final boolean centerClock;
    final boolean showDate;
    final String winterTheme; // "auto" | "on" | "off"
    final List<String> photoIds;
    final long intervalMs;
    final boolean fitContain;
    final FrameNote note;

    SettingsData(int revision, JSONObject rawDisplay, boolean centerClock, boolean showDate,
        String winterTheme, List<String> photoIds, long intervalMs, boolean fitContain, FrameNote note) {
      this.revision = revision; this.rawDisplay = rawDisplay;
      this.centerClock = centerClock; this.showDate = showDate;
      this.winterTheme = winterTheme; this.photoIds = photoIds;
      this.intervalMs = intervalMs; this.fitContain = fitContain; this.note = note;
    }
  }

  private final Context context;
  private final File photoCacheDir;
  private String cachedKey;

  CloudApiClient(Context context) {
    this.context = context.getApplicationContext();
    this.photoCacheDir = new File(context.getCacheDir(), "photos");
    if (!photoCacheDir.exists()) photoCacheDir.mkdirs();
  }

  private String deviceKey() {
    if (cachedKey != null) return cachedKey;
    try {
      File file = new File(context.getNoBackupFilesDir(), "device-key");
      byte[] bytes = new byte[64];
      try (FileInputStream in = new FileInputStream(file)) {
        int n = in.read(bytes);
        if (n >= 43 && n <= 44) {
          String k = new String(bytes, 0, n, StandardCharsets.US_ASCII).trim();
          if (k.matches("[A-Za-z0-9_-]{43}")) {
            cachedKey = k;
            return k;
          }
        }
      }
    } catch (Exception e) {
      Log.w(TAG, "device-key read failed: " + e.getMessage());
    }
    return null;
  }

  private HttpURLConnection open(String path, String method) throws Exception {
    URL url = new URL(ORIGIN + path);
    HttpURLConnection conn = (HttpURLConnection) url.openConnection();
    conn.setRequestMethod(method);
    if (!"GET".equals(method)) {
      conn.setRequestProperty("Origin", ORIGIN);
      conn.setRequestProperty("Content-Type", "application/json");
    }
    conn.setConnectTimeout(10_000);
    conn.setReadTimeout(15_000);
    conn.setUseCaches(false);
    String key = deviceKey();
    if (key != null) {
      conn.setRequestProperty("Cookie", "__Host-ramka=" + key);
    }
    conn.setRequestProperty("Accept", "application/json");
    return conn;
  }

  private static String readAll(InputStream in) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
    byte[] buf = new byte[4096];
    int n;
    while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
    return out.toString("UTF-8");
  }

  WeatherData fetchWeather() {
    HttpURLConnection conn = null;
    try {
      conn = open("/ramka/api/weather?range=week", "GET");
      if (conn.getResponseCode() != 200) return null;
      String body = readAll(conn.getInputStream());
      WeatherData weather = parseWeather(new JSONObject(body));
      if (weather != null && !weather.stale) {
        context.getSharedPreferences("forecast", Context.MODE_PRIVATE).edit().putString("last", body).apply();
      }
      return weather;
    } catch (Exception e) {
      Log.w(TAG, "fetchWeather failed: " + e.getMessage());
      return null;
    } finally {
      if (conn != null) conn.disconnect();
    }
  }

  WeatherData cachedWeather() {
    String saved = context.getSharedPreferences("forecast", Context.MODE_PRIVATE).getString("last", null);
    if (saved == null) return null;
    try {
      return parseWeather(new JSONObject(saved).put("status", "stale"));
    } catch (org.json.JSONException invalid) {
      return null;
    }
  }

  static WeatherData parseWeather(JSONObject root) throws org.json.JSONException {
    JSONObject data = root.optJSONObject("data");
    if (data == null) return null;
    JSONObject loc = root.optJSONObject("location");
    String rawCity = loc != null ? loc.optString("label", "Warsaw") : "Warsaw";
    int comma = rawCity.indexOf(',');
    String city = comma > 0 ? rawCity.substring(0, comma).trim() : rawCity.trim();
    String tz = loc != null ? loc.optString("timezone", "Europe/Warsaw") : "Europe/Warsaw";
    JSONObject cur = data.getJSONObject("current");

    List<WeatherHour> hourly = new ArrayList<>();
    JSONArray hArr = data.optJSONArray("hourly");
    JSONArray dArr = data.optJSONArray("daily");
    java.text.SimpleDateFormat clock = new java.text.SimpleDateFormat("HH:mm", Locale.US);
    clock.setTimeZone(TimeZone.getTimeZone(tz));
    long now = parseIsoMillis(cur.optString("at"));
    boolean stale = "stale".equals(root.optString("status"));
    if (stale) now = Math.max(now, System.currentTimeMillis());
    java.text.SimpleDateFormat dates = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US);
    dates.setTimeZone(clock.getTimeZone());
    String today = dates.format(new java.util.Date(now));
    List<WeatherDay> daily = new ArrayList<>();
    if (dArr != null) {
      for (int i = 0; i < Math.min(7, dArr.length()); i++) {
        JSONObject d = dArr.getJSONObject(i);
        if (d.getString("date").compareTo(today) < 0) continue;
        daily.add(new WeatherDay(d.getString("date"), d.optInt("code", 0), d.optDouble("high", 0),
            d.optDouble("low", 0), d.optDouble("precipitationProbability", 0),
            parseIsoMillis(d.optString("sunrise")), parseIsoMillis(d.optString("sunset")), clock));
      }
    }
    if (hArr != null) {
      for (int i = 0; i < Math.min(200, hArr.length()); i++) {
        JSONObject h = hArr.getJSONObject(i);
        long at = parseIsoMillis(h.getString("at"));
        if (at <= now) continue;
        java.util.Date when = new java.util.Date(at);
        String date = dates.format(when);
        WeatherDay match = null;
        for (WeatherDay day : daily) if (day.date.equals(date)) { match = day; break; }
        boolean daylight = match != null && match.rise > 0 && match.set > 0
            ? at >= match.rise && at < match.set : cur.optBoolean("isDay", true);
        WeatherHour hour = new WeatherHour(clock.format(when), date, h.optBoolean("isDay", daylight),
            h.getInt("code"), h.getDouble("temperature"), h.getDouble("precipitationProbability"));
        if (hourly.size() < 24) hourly.add(hour);
        if (match != null) match.hours.add(hour);
      }
    }

    long updated = parseIsoMillis(root.optString("updatedAt"));
    if (updated <= 0) updated = parseIsoMillis(cur.optString("at"));
    if (updated <= 0 || (stale && System.currentTimeMillis() - updated > 86_400_000L)) return null;
    return new WeatherData(updated, stale, city, tz,
        cur.optInt("code", 0),
        cur.optBoolean("isDay", true),
        cur.optDouble("temperature", 0),
        cur.optDouble("feelsLike", cur.optDouble("temperature", 0)),
        cur.optDouble("windKmh", 0),
        hourly, daily);
  }

  JSONObject pairing(String path, boolean post) throws Exception {
    HttpURLConnection conn = open("/ramka/api/settings/pairings" + path, post ? "POST" : "GET");
    try {
      if (post) {
        conn.setDoOutput(true);
        try (OutputStream out = conn.getOutputStream()) {
          out.write("{}".getBytes(StandardCharsets.UTF_8));
        }
      }
      int status = conn.getResponseCode();
      if (status != 200 && status != 201) throw new java.io.IOException("HTTP " + status);
      return new JSONObject(readAll(conn.getInputStream()));
    } finally {
      conn.disconnect();
    }
  }

  SettingsData fetchSettings() {
    return fetchSettings(-1);
  }

  SettingsData fetchSettings(int since) {
    HttpURLConnection conn = null;
    try {
      String path = "/ramka/api/settings?view=display&locale=1";
      conn = open(since < 0 ? path : path + "&since=" + since, "GET");
      if (conn.getResponseCode() != 200) return null;
      JSONObject root = new JSONObject(readAll(conn.getInputStream()));
      int rev = root.getInt("revision");
      if (rev == since) return null;
      JSONObject display = root.optJSONObject("display");
      if (display == null) return null;
      SettingsData settings = parseSettings(rev, display);
      settings.region = FrameRegion.fromSettings(root);
      settings.needsSetup = root.optBoolean("needsSetup");
      return settings;
    } catch (Exception e) {
      Log.w(TAG, "fetchSettings failed: " + e.getMessage());
      return null;
    } finally {
      if (conn != null) conn.disconnect();
    }
  }

  SettingsData saveNote(SettingsData current, FrameNote nextNote) {
    if (current == null || current.rawDisplay == null) return null;
    HttpURLConnection conn = null;
    try {
      JSONObject displayCopy = new JSONObject(current.rawDisplay.toString());
      JSONObject ss = displayCopy.optJSONObject("screensaver");
      if (ss == null) {
        ss = new JSONObject();
        displayCopy.put("screensaver", ss);
      }
      ss.put("note", nextNote == null ? JSONObject.NULL : nextNote.toJson());

      JSONObject payload = new JSONObject();
      payload.put("expectedRevision", current.revision);
      payload.put("display", displayCopy);

      conn = open("/ramka/api/settings", "PATCH");
      conn.setDoOutput(true);
      byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
      try (OutputStream os = conn.getOutputStream()) {
        os.write(body);
      }
      int code = conn.getResponseCode();
      if (code == 200) {
        JSONObject root = new JSONObject(readAll(conn.getInputStream()));
        return parseSettings(root.optInt("revision", current.revision + 1), root.getJSONObject("display"));
      }
      Log.w(TAG, "saveNote HTTP " + code);
      return null;
    } catch (Exception e) {
      Log.w(TAG, "saveNote failed: " + e.getMessage());
      return null;
    } finally {
      if (conn != null) conn.disconnect();
    }
  }

  private static SettingsData parseSettings(int rev, JSONObject display) {
    JSONObject ss = display.optJSONObject("screensaver");
    boolean centerClock = false;
    boolean showDate = true;
    String winterTheme = "auto";
    List<String> photoIds = new ArrayList<>();
    long intervalMs = 3L * 60 * 60 * 1000;
    boolean fitContain = false;
    FrameNote note = null;

    if (ss != null) {
      winterTheme = ss.optString("winterTheme", "auto");
      JSONObject clk = ss.optJSONObject("clock");
      if (clk != null) {
        showDate = clk.optBoolean("showDate", true);
        double x = clk.optDouble("x", 10);
        double y = clk.optDouble("y", 80);
        double scale = clk.optDouble("scale", 1.0);
        centerClock = Math.abs(x - 50) < 10 && Math.abs(y - 50) < 10 && scale >= 1.2;
      }
      JSONObject bg = ss.optJSONObject("background");
      if (bg != null) {
        String kind = bg.optString("kind", "");
        if ("image".equals(kind)) {
          String id = bg.optString("assetId", "");
          if (!id.isEmpty()) photoIds.add(id);
        } else if ("slideshow".equals(kind)) {
          JSONArray arr = bg.optJSONArray("assetIds");
          if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
              String id = arr.optString(i, "");
              if (!id.isEmpty()) photoIds.add(id);
            }
          }
          intervalMs = Math.max(5_000L, bg.optLong("intervalSeconds", 10800) * 1000L);
          fitContain = "contain".equals(bg.optString("fit", "cover"));
        }
      }
      JSONObject n = ss.optJSONObject("note");
      if (n != null) {
        String text = n.isNull("text") ? null : n.optString("text", null);
        String drawing = n.isNull("drawing") ? null : n.optString("drawing", null);
        String exp = n.isNull("expiresAt") ? null : n.optString("expiresAt", null);
        if ((text != null && !text.isEmpty()) || (drawing != null && !drawing.isEmpty())) {
          FrameNote candidate = new FrameNote(text, drawing, exp);
          if (!candidate.isExpired()) note = candidate;
        }
      }
    }
    return new SettingsData(rev, display, centerClock, showDate, winterTheme, photoIds, intervalMs, fitContain, note);
  }

  void retainPhotos(List<String> active) {
    PhotoCache.prune(photoCacheDir, active);
  }

  /** Downloads (with local disk cache) and decodes a photo in RGB_565 at 1280x800 for Mali-400 MP speed. */
  Bitmap fetchPhoto(String assetId) {
    if (assetId == null || !assetId.matches("[A-Za-z0-9_-]{4,128}")) return null;
    File cached = new File(photoCacheDir, assetId + ".bin");
    if (!cached.isFile() || cached.length() == 0) {
      HttpURLConnection conn = null;
      try {
        conn = open("/ramka/api/background/" + assetId, "GET");
        conn.setRequestProperty("Accept", "image/*");
        if (conn.getResponseCode() != 200) return null;
        File tmp = new File(photoCacheDir, assetId + ".tmp");
        try (InputStream in = conn.getInputStream(); FileOutputStream out = new FileOutputStream(tmp)) {
          byte[] buf = new byte[16 * 1024];
          int n;
          while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        }
        if (!tmp.renameTo(cached)) return null;
      } catch (Exception e) {
        Log.w(TAG, "Photo download failed");
        return null;
      } finally {
        if (conn != null) conn.disconnect();
        new File(photoCacheDir, assetId + ".tmp").delete();
      }
    }
    try {
      BitmapFactory.Options bounds = new BitmapFactory.Options();
      bounds.inJustDecodeBounds = true;
      BitmapFactory.decodeFile(cached.getAbsolutePath(), bounds);
      int sample = 1;
      while (bounds.outWidth / (sample * 2) >= 1280 && bounds.outHeight / (sample * 2) >= 800) {
        sample *= 2;
      }
      BitmapFactory.Options opts = new BitmapFactory.Options();
      opts.inSampleSize = sample;
      opts.inPreferredConfig = Bitmap.Config.RGB_565;
      Bitmap decoded = BitmapFactory.decodeFile(cached.getAbsolutePath(), opts);
      if (decoded == null) cached.delete();
      return decoded;
    } catch (Throwable t) {
      Log.w(TAG, "decodePhoto failed: " + t.getMessage());
      return null;
    }
  }

  static Bitmap decodeDataUrlBitmap(String dataUrl) {
    if (dataUrl == null) return null;
    int comma = dataUrl.indexOf(',');
    if (comma < 0) return null;
    try {
      byte[] bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT);
      return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
    } catch (Exception e) {
      return null;
    }
  }

  static String encodeBitmapDataUrl(Bitmap bmp) {
    ByteArrayOutputStream baos = new ByteArrayOutputStream(16 * 1024);
    bmp.compress(Bitmap.CompressFormat.PNG, 92, baos);
    return "data:image/png;base64," + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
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
            wet = true; break;
          }
        }
      }
      if (wet || w.currentTemp <= 0.5) {
        return w.currentTemp <= 0.0 ? FrameRegion.text("Uwaga: ślisko / gołoledź", "Icy conditions") : FrameRegion.text("Uwaga: możliwa gołoledź", "Possible ice");
      }
    }
    return null;
  }

  static String rainSummary(WeatherData w) {
    if (w == null) return FrameRegion.text("Bez opadów", "No rain");
    for (int i = 0; i < Math.min(8, w.hourly.size()); i++) {
      WeatherHour h = w.hourly.get(i);
      if (h.precipProb >= 40) {
        String hm = h.localTime;
        return String.format(Locale.US, FrameRegion.text("Możliwe opady ok. %s (%d%%)", "Rain possible around %s (%d%%)"), hm, Math.round(h.precipProb));
      }
    }
    return FrameRegion.text("Bez opadów", "No rain");
  }

  static String formatTemp(double t) {
    return Math.round(t) + "°";
  }

  private static long parseIsoMillis(String iso) {
    // Parses YYYY-MM-DDTHH:MM:SS(.sss)Z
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
