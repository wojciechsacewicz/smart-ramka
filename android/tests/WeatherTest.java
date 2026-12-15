package app.smartramka;

import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.HashSet;
import java.util.Set;
import javax.net.ssl.X509TrustManager;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class WeatherTest {
  public static void main(String[] args) throws Exception {
    if (!Forecast.CloseTarget.accepts(1207, 63, false)
        || !Forecast.CloseTarget.accepts(1242, 62, false)
        || !Forecast.CloseTarget.accepts(1264, 66, true)
        || Forecast.CloseTarget.accepts(1159, 63, false)
        || Forecast.CloseTarget.accepts(1207, 110, false)
        || Forecast.CloseTarget.accepts(1207, 140, true))
      throw new AssertionError("Forecast close touch target and release tolerance");
    for (String host : new String[] {"api.open-meteo.com", "geocoding-api.open-meteo.com"}) {
      javax.net.ssl.HttpsURLConnection connection = WeatherClient.openConnection(new java.net.URL("https://" + host), 10000);
      if (connection.getInstanceFollowRedirects()
          || connection.getSSLSocketFactory() != WeatherClient.sslSocketFactory()
          || connection.getHostnameVerifier() != javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier())
        throw new AssertionError(host);
      connection.disconnect();
    }
    for (String invalid : new String[] {"http://api.open-meteo.com", "https://geocoding-api.open-meteo.com.example.org",
        "https://user@api.open-meteo.com", "https://api.open-meteo.com:8443"}) {
      try {
        WeatherClient.openConnection(new java.net.URL(invalid), 10000);
        throw new AssertionError(invalid);
      } catch (java.io.IOException expected) {}
    }
    JSONObject root = new JSONObject();
    root.put("location", new JSONObject().put("timezone", "Europe/Warsaw"));
    JSONObject data = new JSONObject();
    root.put("data", data);
    data.put("current", new JSONObject().put("at", "2026-12-13T14:00:00.000Z").put("isDay", true));
    data.put("daily", new JSONArray().put(new JSONObject().put("date", "2026-12-13")
        .put("sunrise", "2026-12-13T07:00:00.000Z").put("sunset", "2026-12-13T14:30:00.000Z")));
    JSONArray hours = new JSONArray();
    for (int hour = 14; hour <= 23; hour++) {
      hours.put(new JSONObject().put("at", "2026-12-13T" + hour + ":00:00.000Z")
          .put("temperature", 3).put("code", 0).put("precipitationProbability", 45));
    }
    data.getJSONArray("daily").put(new JSONObject().put("date", "2026-12-14")
        .put("sunrise", "2026-12-14T07:00:00.000Z").put("sunset", "2026-12-14T14:30:00.000Z"));
    for (int hour = 0; hour < 23; hour++) {
      hours.put(new JSONObject().put("at", String.format(java.util.Locale.US, "2026-12-14T%02d:00:00.000Z", hour))
          .put("temperature", 3).put("code", 2).put("precipitationProbability", 0));
    }
    data.put("hourly", hours);
    FrameModels.WeatherData w = WeatherClient.parseWeather(root);
    if (w.hourly.size() != 24 || !"16:00".equals(w.hourly.get(0).localTime)
        || w.hourly.get(0).daylight || !FrameModels.rainSummary(w).contains("16:00"))
      throw new AssertionError("Expected the first future hour in Warsaw after sunset");
    FrameModels.WeatherDay tomorrow = w.daily.get(1);
    if (tomorrow.hours.size() != 24 || !"00:00".equals(tomorrow.hours.get(0).localTime)
        || !"23:00".equals(tomorrow.hours.get(23).localTime) || !tomorrow.hours.get(8).daylight
        || tomorrow.hours.get(16).daylight || !"08:00".equals(tomorrow.sunrise))
      throw new AssertionError("Wrong day boundary, sunrise or sunset");
    if (!w.fresh(w.updatedAt + 899_999L) || w.fresh(w.updatedAt + 900_000L) || w.fresh(w.updatedAt - 1))
      throw new AssertionError("Unexpected refresh boundary");
    root.put("updatedAt", "2026-12-13T14:59:00Z");
    if (WeatherClient.parseWeather(root).fresh(java.time.Instant.parse("2026-12-13T15:00:00Z").toEpochMilli()))
      throw new AssertionError("Refresh at hour rollover");
    java.time.Instant now = java.time.Instant.now();
    root.put("status", "stale").put("updatedAt", now.minusSeconds(90000).toString());
    if (WeatherClient.parseWeather(root) != null) throw new AssertionError("Cache older than one day");
    root.put("updatedAt", now.minusSeconds(900).toString());
    data.getJSONObject("current").put("at", now.minusSeconds(900).toString());
    data.put("daily", new JSONArray().put(new JSONObject().put("date", "2000-01-01")));
    data.put("hourly", new JSONArray().put(hours.getJSONObject(0).put("at", now.minusSeconds(120).toString()))
        .put(hours.getJSONObject(1).put("at", now.plusSeconds(1800).toString())));
    w = WeatherClient.parseWeather(root);
    if (w == null || !w.stale || w.fresh(w.updatedAt) || !w.daily.isEmpty() || w.hourly.size() != 1)
      throw new AssertionError("Stale forecast must skip previous days and hours");

    testOpenMeteoConversion();
    testAndroid6TlsTrust();
    System.out.println("Direct Open-Meteo weather, Android 6 TLS, hourly/daily and offline cache passed");
  }

  private static void testOpenMeteoConversion() throws Exception {
    FrameModels.WeatherLocation ny = new FrameModels.WeatherLocation("New York, US", 40.7128, -74.006, "America/New_York");
    String url = WeatherClient.buildForecastUrl(ny);
    if (!url.startsWith("https://api.open-meteo.com/v1/forecast?")
        || !url.contains("timezone=America%2FNew_York")
        || !url.contains("timeformat=unixtime")
        || !url.contains("forecast_days=7")) {
      throw new AssertionError("Unexpected Open-Meteo URL: " + url);
    }

    long curSec = java.time.Instant.parse("2026-12-13T14:00:00Z").getEpochSecond();
    JSONObject upstream = new JSONObject();
    upstream.put("current", new JSONObject()
        .put("time", curSec)
        .put("temperature_2m", 4.2)
        .put("apparent_temperature", 1.1)
        .put("weather_code", 61)
        .put("wind_speed_10m", 18.5)
        .put("is_day", 1));
    JSONArray hTime = new JSONArray();
    JSONArray hTemp = new JSONArray();
    JSONArray hPrecip = new JSONArray();
    JSONArray hCode = new JSONArray();
    JSONArray hIsDay = new JSONArray();
    for (int offset = -2; offset <= 5; offset++) {
      hTime.put(curSec + offset * 3600L);
      hTemp.put(4.0 + offset);
      hPrecip.put(offset == 2 ? JSONObject.NULL : 40);
      hCode.put(offset == 1 ? 61 : 2);
      hIsDay.put(offset <= 3 ? 1 : 0);
    }
    upstream.put("hourly", new JSONObject()
        .put("time", hTime)
        .put("temperature_2m", hTemp)
        .put("precipitation_probability", hPrecip)
        .put("weather_code", hCode)
        .put("is_day", hIsDay));

    long d0 = java.time.Instant.parse("2026-12-13T05:00:00Z").getEpochSecond();
    long d1 = java.time.Instant.parse("2026-12-14T05:00:00Z").getEpochSecond();
    upstream.put("daily", new JSONObject()
        .put("time", new JSONArray().put(d0).put(d1))
        .put("temperature_2m_max", new JSONArray().put(8.0).put(6.0))
        .put("temperature_2m_min", new JSONArray().put(1.0).put(-1.0))
        .put("weather_code", new JSONArray().put(61).put(0))
        .put("sunrise", new JSONArray().put(d0 + 7 * 3600L).put(JSONObject.NULL))
        .put("sunset", new JSONArray().put(d0 + 16 * 3600L).put(JSONObject.NULL))
        .put("precipitation_probability_max", new JSONArray().put(75).put(10)));

    long fetchedAt = curSec * 1000L + 60_000L;
    JSONObject snapshot = WeatherClient.convertOpenMeteoToSnapshot(upstream, ny, fetchedAt);
    FrameModels.WeatherData parsed = WeatherClient.parseWeather(snapshot);
    if (parsed == null || !"New York".equals(parsed.city) || !"America/New_York".equals(parsed.timezone)) {
      throw new AssertionError("Location parsing failed");
    }
    if (!parsed.matchesLocation(ny) || parsed.matchesLocation(FrameModels.WeatherLocation.DEFAULT)) {
      throw new AssertionError("Location matching failed");
    }
    if (parsed.hourly.size() != 5 || !"10:00".equals(parsed.hourly.get(0).localTime)) {
      throw new AssertionError("Hourly filter/timezone failed: " + parsed.hourly.size());
    }
    if (parsed.daily.size() != 2 || !"2026-12-13".equals(parsed.daily.get(0).date)
        || !"2026-12-14".equals(parsed.daily.get(1).date) || !parsed.daily.get(1).sunrise.isEmpty()) {
      throw new AssertionError("Daily conversion failed");
    }

    upstream.getJSONObject("hourly").put("temperature_2m", new JSONArray().put(1.0));
    try {
      WeatherClient.convertOpenMeteoToSnapshot(upstream, ny, fetchedAt);
      throw new AssertionError("Mismatched hourly arrays must be rejected");
    } catch (JSONException expected) {}
  }

  private static void testAndroid6TlsTrust() throws Exception {
    X509TrustManager tm = WeatherClient.bundledTrustManager();
    Set<String> fps = new HashSet<>();
    for (X509Certificate cert : tm.getAcceptedIssuers()) {
      fps.add(sha256Hex(cert.getEncoded()));
    }
    if (!fps.contains("96bcec06264976f37460779acf28c5a7cfe8a3c0aae11a8ffcee05c0bddf08c6")
        || !fps.contains("69729b8e15a86efc177a57afb7171dfc64add28c2fca8cf1507e34453ccb1470")) {
      throw new AssertionError("Missing expected ISRG Root X1/X2 fingerprints: " + fps);
    }
    try {
      tm.checkServerTrusted(new X509Certificate[0], "RSA");
      throw new AssertionError("Empty certificate chain must be rejected");
    } catch (IllegalArgumentException | CertificateException expected) {}
    if (WeatherClient.sslSocketFactory() == null) {
      throw new AssertionError("SSL socket factory unavailable");
    }
  }

  private static String sha256Hex(byte[] data) throws Exception {
    byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
    StringBuilder sb = new StringBuilder(digest.length * 2);
    for (byte b : digest) {
      sb.append(String.format(java.util.Locale.US, "%02x", b & 0xff));
    }
    return sb.toString();
  }
}
