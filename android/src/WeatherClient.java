package app.smartramka;

import android.content.Context;
import android.util.Log;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class WeatherClient {
  private static final String TAG = MainActivity.TAG;
  private static final String FORECAST_ENDPOINT = "https://api.open-meteo.com/v1/forecast";
  static final int MAX_RESPONSE_BYTES = 262_144;
  private static final int MAX_HOURLY_ENTRIES = 200;
  private static final int MAX_DAILY_ENTRIES = 7;

  // Android 6.0.1 predates ISRG Root X1/X2, which sign api.open-meteo.com via Let's Encrypt.
  private static final String ISRG_ROOT_X1_PEM =
      "-----BEGIN CERTIFICATE-----\n"
      + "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\n"
      + "-----END CERTIFICATE-----\n";

  private static final String ISRG_ROOT_X2_PEM =
      "-----BEGIN CERTIFICATE-----\n"
      + "MIICGzCCAaGgAwIBAgIQQdKd0XLq7qeAwSxs6S+HUjAKBggqhkjOPQQDAzBPMQsw\n"
      + "CQYDVQQGEwJVUzEpMCcGA1UEChMgSW50ZXJuZXQgU2VjdXJpdHkgUmVzZWFyY2gg\n"
      + "R3JvdXAxFTATBgNVBAMTDElTUkcgUm9vdCBYMjAeFw0yMDA5MDQwMDAwMDBaFw00\n"
      + "MDA5MTcxNjAwMDBaME8xCzAJBgNVBAYTAlVTMSkwJwYDVQQKEyBJbnRlcm5ldCBT\n"
      + "ZWN1cml0eSBSZXNlYXJjaCBHcm91cDEVMBMGA1UEAxMMSVNSRyBSb290IFgyMHYw\n"
      + "EAYHKoZIzj0CAQYFK4EEACIDYgAEzZvVn4CDCuwJSvMWSj5cz3es3mcFDR0HttwW\n"
      + "+1qLFNvicWDEukWVEYmO6gbf9yoWHKS5xcUy4APgHoIYOIvXRdgKam7mAHf7AlF9\n"
      + "ItgKbppbd9/w+kHsOdx1ymgHDB/qo0IwQDAOBgNVHQ8BAf8EBAMCAQYwDwYDVR0T\n"
      + "AQH/BAUwAwEB/zAdBgNVHQ4EFgQUfEKWrt5LSDv6kviejM9ti6lyN5UwCgYIKoZI\n"
      + "zj0EAwMDaAAwZQIwe3lORlCEwkSHRhtFcP9Ymd70/aTSVaYgLXTWNLxBo1BfASdW\n"
      + "tL4ndQavEi51mI38AjEAi/V3bNTIZargCyzuFJ0nN6T5U6VR5CmD1/iQMVtCnwr1\n"
      + "/q4AaOeMSQ+2b1tbFfLn\n"
      + "-----END CERTIFICATE-----\n";

  private static volatile SSLSocketFactory cachedSocketFactory;

  private final Context context;

  WeatherClient(Context context) {
    this.context = context.getApplicationContext();
  }

  FrameModels.WeatherData fetch(FrameModels.WeatherLocation location) {
    FrameModels.WeatherLocation target = location != null ? location : FrameModels.WeatherLocation.DEFAULT;
    HttpsURLConnection conn = null;
    try {
      conn = openConnection(new URL(buildForecastUrl(target)), 15_000);
      if (conn.getResponseCode() != 200) return null;
      String body = readBounded(conn.getInputStream(), MAX_RESPONSE_BYTES);
      long fetchedAt = System.currentTimeMillis();
      JSONObject snapshot = convertOpenMeteoToSnapshot(new JSONObject(body), target, fetchedAt);
      FrameModels.WeatherData weather = parseWeather(snapshot);
      if (weather != null && !weather.stale) {
        context.getSharedPreferences("forecast", Context.MODE_PRIVATE)
            .edit().putString("last", snapshot.toString()).apply();
      }
      return weather;
    } catch (Exception e) {
      Log.w(TAG, "Direct Open-Meteo fetch failed: " + e.getMessage());
      return null;
    } finally {
      if (conn != null) conn.disconnect();
    }
  }

  FrameModels.WeatherData cached(FrameModels.WeatherLocation expected) {
    String saved = context.getSharedPreferences("forecast", Context.MODE_PRIVATE).getString("last", null);
    if (saved == null) return null;
    try {
      FrameModels.WeatherData data = parseWeather(new JSONObject(saved).put("status", "stale"));
      if (data == null || !data.matchesLocation(expected)) return null;
      return data;
    } catch (JSONException invalid) {
      return null;
    }
  }

  FrameModels.WeatherLocation cachedLocation() {
    String saved = context.getSharedPreferences("forecast", Context.MODE_PRIVATE).getString("last", null);
    if (saved == null) return null;
    try {
      JSONObject loc = new JSONObject(saved).optJSONObject("location");
      if (loc == null || !loc.has("latitude") || !loc.has("longitude")) return null;
      return FrameModels.WeatherLocation.fromJson(loc);
    } catch (JSONException invalid) {
      return null;
    }
  }

  static String buildForecastUrl(FrameModels.WeatherLocation location) throws IOException {
    FrameModels.WeatherLocation loc = location != null ? location : FrameModels.WeatherLocation.DEFAULT;
    StringBuilder sb = new StringBuilder(FORECAST_ENDPOINT);
    sb.append("?latitude=").append(String.format(Locale.US, "%.6f", loc.latitude));
    sb.append("&longitude=").append(String.format(Locale.US, "%.6f", loc.longitude));
    sb.append("&timezone=").append(URLEncoder.encode(loc.timezone, "UTF-8"));
    sb.append("&current=temperature_2m,apparent_temperature,weather_code,wind_speed_10m,is_day");
    sb.append("&hourly=temperature_2m,precipitation_probability,weather_code,is_day");
    sb.append("&daily=temperature_2m_max,temperature_2m_min,weather_code,sunrise,sunset,precipitation_probability_max");
    sb.append("&forecast_days=7&timeformat=unixtime&wind_speed_unit=kmh&temperature_unit=celsius");
    return sb.toString();
  }

  static JSONObject convertOpenMeteoToSnapshot(JSONObject upstream, FrameModels.WeatherLocation location,
      long fetchedAtMs) throws JSONException {
    FrameModels.WeatherLocation loc = location != null ? location : FrameModels.WeatherLocation.DEFAULT;
    JSONObject cur = upstream.getJSONObject("current");
    JSONObject hourly = upstream.getJSONObject("hourly");
    JSONObject daily = upstream.getJSONObject("daily");

    long curTimeSec = requireUnixSeconds(cur, "time");
    int curIsDay = requireZeroOrOne(cur, "is_day");
    JSONObject outCurrent = new JSONObject()
        .put("at", FrameModels.formatIsoMillis(curTimeSec * 1000L))
        .put("temperature", requireFinite(cur, "temperature_2m"))
        .put("feelsLike", requireFinite(cur, "apparent_temperature"))
        .put("code", requireInt(cur, "weather_code"))
        .put("windKmh", requireFinite(cur, "wind_speed_10m"))
        .put("isDay", curIsDay == 1);

    JSONArray hTime = hourly.getJSONArray("time");
    JSONArray hTemp = hourly.getJSONArray("temperature_2m");
    JSONArray hPrecip = hourly.getJSONArray("precipitation_probability");
    JSONArray hCode = hourly.getJSONArray("weather_code");
    JSONArray hIsDay = hourly.optJSONArray("is_day");
    int hLen = hTime.length();
    if (hLen > MAX_HOURLY_ENTRIES || hTemp.length() != hLen || hPrecip.length() != hLen || hCode.length() != hLen
        || (hIsDay != null && hIsDay.length() != hLen)) {
      throw new JSONException("Invalid hourly arrays");
    }
    JSONArray outHourly = new JSONArray();
    for (int i = 0; i < hLen; i++) {
      long sec = requireUnixSecondsAt(hTime, i);
      if (sec < curTimeSec) continue;
      JSONObject entry = new JSONObject()
          .put("at", FrameModels.formatIsoMillis(sec * 1000L))
          .put("temperature", requireFiniteAt(hTemp, i))
          .put("precipitationProbability", clampPercent(hPrecip.isNull(i) ? 0.0 : requireFiniteAt(hPrecip, i)))
          .put("code", requireIntAt(hCode, i));
      if (hIsDay != null && !hIsDay.isNull(i)) {
        entry.put("isDay", requireZeroOrOneAt(hIsDay, i) == 1);
      }
      outHourly.put(entry);
    }

    JSONArray dTime = daily.getJSONArray("time");
    JSONArray dHigh = daily.getJSONArray("temperature_2m_max");
    JSONArray dLow = daily.getJSONArray("temperature_2m_min");
    JSONArray dCode = daily.getJSONArray("weather_code");
    JSONArray dSunrise = daily.getJSONArray("sunrise");
    JSONArray dSunset = daily.getJSONArray("sunset");
    JSONArray dPrecip = daily.getJSONArray("precipitation_probability_max");
    int dLen = dTime.length();
    if (dHigh.length() != dLen || dLow.length() != dLen || dCode.length() != dLen
        || dSunrise.length() != dLen || dSunset.length() != dLen || dPrecip.length() != dLen) {
      throw new JSONException("Invalid daily arrays");
    }
    SimpleDateFormat localDate = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
    localDate.setTimeZone(TimeZone.getTimeZone(loc.timezone));
    JSONArray outDaily = new JSONArray();
    for (int i = 0; i < Math.min(MAX_DAILY_ENTRIES, dLen); i++) {
      long sec = requireUnixSecondsAt(dTime, i);
      Object riseVal = JSONObject.NULL;
      if (!dSunrise.isNull(i)) {
        long r = requireUnixSecondsAt(dSunrise, i);
        if (r > 0) riseVal = FrameModels.formatIsoMillis(r * 1000L);
      }
      Object setVal = JSONObject.NULL;
      if (!dSunset.isNull(i)) {
        long s = requireUnixSecondsAt(dSunset, i);
        if (s > 0) setVal = FrameModels.formatIsoMillis(s * 1000L);
      }
      outDaily.put(new JSONObject()
          .put("date", localDate.format(new Date(sec * 1000L)))
          .put("high", requireFiniteAt(dHigh, i))
          .put("low", requireFiniteAt(dLow, i))
          .put("code", requireIntAt(dCode, i))
          .put("sunrise", riseVal)
          .put("sunset", setVal)
          .put("precipitationProbability", clampPercent(dPrecip.isNull(i) ? 0.0 : requireFiniteAt(dPrecip, i))));
    }

    JSONObject data = new JSONObject()
        .put("current", outCurrent)
        .put("hourly", outHourly)
        .put("daily", outDaily);

    return new JSONObject()
        .put("schemaVersion", 1)
        .put("status", "connected")
        .put("updatedAt", FrameModels.formatIsoMillis(fetchedAtMs))
        .put("location", loc.toJson())
        .put("attribution", "Open-Meteo")
        .put("data", data);
  }

  static FrameModels.WeatherData parseWeather(JSONObject root) throws JSONException {
    JSONObject data = root.optJSONObject("data");
    if (data == null) return null;
    JSONObject loc = root.optJSONObject("location");
    String rawCity = loc != null ? loc.optString("label", "Warsaw") : "Warsaw";
    int comma = rawCity.indexOf(',');
    String city = comma > 0 ? rawCity.substring(0, comma).trim() : rawCity.trim();
    String tz = loc != null ? loc.optString("timezone", "Europe/Warsaw") : "Europe/Warsaw";
    double lat = loc != null && loc.has("latitude") && !loc.isNull("latitude") ? loc.optDouble("latitude", Double.NaN) : Double.NaN;
    double lon = loc != null && loc.has("longitude") && !loc.isNull("longitude") ? loc.optDouble("longitude", Double.NaN) : Double.NaN;
    JSONObject cur = data.getJSONObject("current");

    List<FrameModels.WeatherHour> hourly = new ArrayList<>();
    JSONArray hArr = data.optJSONArray("hourly");
    JSONArray dArr = data.optJSONArray("daily");
    SimpleDateFormat clock = new SimpleDateFormat("HH:mm", Locale.US);
    clock.setTimeZone(TimeZone.getTimeZone(tz));
    long now = FrameModels.parseIsoMillis(cur.optString("at"));
    boolean stale = "stale".equals(root.optString("status"));
    if (stale) now = Math.max(now, System.currentTimeMillis());
    SimpleDateFormat dates = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
    dates.setTimeZone(clock.getTimeZone());
    String today = dates.format(new Date(now));
    List<FrameModels.WeatherDay> daily = new ArrayList<>();
    if (dArr != null) {
      for (int i = 0; i < Math.min(MAX_DAILY_ENTRIES, dArr.length()); i++) {
        JSONObject d = dArr.getJSONObject(i);
        if (d.getString("date").compareTo(today) < 0) continue;
        daily.add(new FrameModels.WeatherDay(d.getString("date"), d.optInt("code", 0), d.optDouble("high", 0),
            d.optDouble("low", 0), d.optDouble("precipitationProbability", 0),
            FrameModels.parseIsoMillis(d.optString("sunrise")),
            FrameModels.parseIsoMillis(d.optString("sunset")), clock));
      }
    }
    if (hArr != null) {
      for (int i = 0; i < Math.min(MAX_HOURLY_ENTRIES, hArr.length()); i++) {
        JSONObject h = hArr.getJSONObject(i);
        long at = FrameModels.parseIsoMillis(h.getString("at"));
        if (at <= now) continue;
        Date when = new Date(at);
        String date = dates.format(when);
        FrameModels.WeatherDay match = null;
        for (FrameModels.WeatherDay day : daily) {
          if (day.date.equals(date)) {
            match = day;
            break;
          }
        }
        boolean daylight = match != null && match.rise > 0 && match.set > 0
            ? at >= match.rise && at < match.set : cur.optBoolean("isDay", true);
        FrameModels.WeatherHour hour = new FrameModels.WeatherHour(clock.format(when), date,
            h.optBoolean("isDay", daylight), h.getInt("code"), h.getDouble("temperature"),
            h.getDouble("precipitationProbability"));
        if (hourly.size() < 24) hourly.add(hour);
        if (match != null) match.hours.add(hour);
      }
    }

    long updated = FrameModels.parseIsoMillis(root.optString("updatedAt"));
    if (updated <= 0) updated = FrameModels.parseIsoMillis(cur.optString("at"));
    if (updated <= 0 || (stale && System.currentTimeMillis() - updated > 86_400_000L)) return null;
    return new FrameModels.WeatherData(updated, stale, city, tz, lat, lon,
        cur.optInt("code", 0),
        cur.optBoolean("isDay", true),
        cur.optDouble("temperature", 0),
        cur.optDouble("feelsLike", cur.optDouble("temperature", 0)),
        cur.optDouble("windKmh", 0),
        hourly, daily);
  }

  static HttpsURLConnection openConnection(URL url, int readTimeout) throws Exception {
    if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null || url.getPort() != -1
        || !("api.open-meteo.com".equals(url.getHost()) || "geocoding-api.open-meteo.com".equals(url.getHost()))) {
      throw new IOException("Unexpected Open-Meteo endpoint");
    }
    HttpsURLConnection conn = (HttpsURLConnection) url.openConnection();
    conn.setSSLSocketFactory(sslSocketFactory());
    conn.setInstanceFollowRedirects(false);
    conn.setRequestMethod("GET");
    conn.setConnectTimeout(10_000);
    conn.setReadTimeout(readTimeout);
    conn.setUseCaches(false);
    conn.setRequestProperty("Accept", "application/json");
    return conn;
  }

  static SSLSocketFactory sslSocketFactory() throws Exception {
    SSLSocketFactory factory = cachedSocketFactory;
    if (factory != null) return factory;
    synchronized (WeatherClient.class) {
      if (cachedSocketFactory != null) return cachedSocketFactory;
      X509TrustManager systemTm = defaultSystemTrustManager();
      X509TrustManager bundledTm = bundledTrustManager();
      X509TrustManager composite = new CompositeTrustManager(systemTm, bundledTm);
      SSLContext ctx;
      try {
        ctx = SSLContext.getInstance("TLSv1.2");
      } catch (Exception fallback) {
        ctx = SSLContext.getInstance("TLS");
      }
      ctx.init(null, new TrustManager[]{composite}, null);
      cachedSocketFactory = ctx.getSocketFactory();
      return cachedSocketFactory;
    }
  }

  static X509TrustManager bundledTrustManager() throws Exception {
    CertificateFactory cf = CertificateFactory.getInstance("X.509");
    KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
    ks.load(null, null);
    ks.setCertificateEntry("isrg-root-x1", parsePem(cf, ISRG_ROOT_X1_PEM));
    ks.setCertificateEntry("isrg-root-x2", parsePem(cf, ISRG_ROOT_X2_PEM));
    TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    tmf.init(ks);
    return extractX509(tmf.getTrustManagers());
  }

  private static X509TrustManager defaultSystemTrustManager() throws Exception {
    TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    tmf.init((KeyStore) null);
    return extractX509(tmf.getTrustManagers());
  }

  private static Certificate parsePem(CertificateFactory cf, String pem) throws Exception {
    return cf.generateCertificate(new ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII)));
  }

  private static X509TrustManager extractX509(TrustManager[] managers) {
    for (TrustManager tm : managers) {
      if (tm instanceof X509TrustManager) return (X509TrustManager) tm;
    }
    throw new IllegalStateException("No X509TrustManager available");
  }

  private static final class CompositeTrustManager implements X509TrustManager {
    private final X509TrustManager primary;
    private final X509TrustManager secondary;
    private final X509Certificate[] issuers;

    CompositeTrustManager(X509TrustManager primary, X509TrustManager secondary) {
      this.primary = primary;
      this.secondary = secondary;
      X509Certificate[] a = primary.getAcceptedIssuers();
      X509Certificate[] b = secondary.getAcceptedIssuers();
      this.issuers = new X509Certificate[a.length + b.length];
      System.arraycopy(a, 0, issuers, 0, a.length);
      System.arraycopy(b, 0, issuers, a.length, b.length);
    }

    @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
      primary.checkClientTrusted(chain, authType);
    }

    @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
      try {
        primary.checkServerTrusted(chain, authType);
      } catch (CertificateException primaryError) {
        try {
          secondary.checkServerTrusted(chain, authType);
        } catch (CertificateException secondaryError) {
          throw primaryError;
        }
      }
    }

    @Override public X509Certificate[] getAcceptedIssuers() {
      return issuers.clone();
    }
  }

  private static String readBounded(InputStream in, int maxBytes) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
    byte[] buf = new byte[4096];
    int total = 0;
    int n;
    while ((n = in.read(buf)) >= 0) {
      total += n;
      if (total > maxBytes) throw new IOException("Weather response too large");
      out.write(buf, 0, n);
    }
    return out.toString("UTF-8");
  }

  private static double requireFinite(JSONObject obj, String key) throws JSONException {
    Object val = obj.get(key);
    if (!(val instanceof Number)) throw new JSONException(key);
    double d = ((Number) val).doubleValue();
    if (Double.isNaN(d) || Double.isInfinite(d)) throw new JSONException(key);
    return d;
  }

  private static double requireFiniteAt(JSONArray arr, int idx) throws JSONException {
    Object val = arr.get(idx);
    if (!(val instanceof Number)) throw new JSONException("number@" + idx);
    double d = ((Number) val).doubleValue();
    if (Double.isNaN(d) || Double.isInfinite(d)) throw new JSONException("number@" + idx);
    return d;
  }

  private static int requireInt(JSONObject obj, String key) throws JSONException {
    double d = requireFinite(obj, key);
    if (d != (int) d) throw new JSONException(key);
    return (int) d;
  }

  private static int requireIntAt(JSONArray arr, int idx) throws JSONException {
    double d = requireFiniteAt(arr, idx);
    if (d != (int) d) throw new JSONException("int@" + idx);
    return (int) d;
  }

  private static int requireZeroOrOne(JSONObject obj, String key) throws JSONException {
    int v = requireInt(obj, key);
    if (v != 0 && v != 1) throw new JSONException(key);
    return v;
  }

  private static int requireZeroOrOneAt(JSONArray arr, int idx) throws JSONException {
    int v = requireIntAt(arr, idx);
    if (v != 0 && v != 1) throw new JSONException("bool@" + idx);
    return v;
  }

  private static long requireUnixSeconds(JSONObject obj, String key) throws JSONException {
    double d = requireFinite(obj, key);
    return Math.round(d);
  }

  private static long requireUnixSecondsAt(JSONArray arr, int idx) throws JSONException {
    double d = requireFiniteAt(arr, idx);
    return Math.round(d);
  }

  private static double clampPercent(double v) {
    return Math.max(0.0, Math.min(100.0, v));
  }
}
