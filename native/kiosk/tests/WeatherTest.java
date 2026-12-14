package app.smartramka;

import org.json.JSONArray;
import org.json.JSONObject;

public final class WeatherTest {
  public static void main(String[] args) throws Exception {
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
    CloudApiClient.WeatherData w = CloudApiClient.parseWeather(root);
    if (w.hourly.size() != 24 || !"16:00".equals(w.hourly.get(0).localTime)
        || w.hourly.get(0).daylight || !CloudApiClient.rainSummary(w).contains("16:00"))
      throw new AssertionError("Expected the first future hour in Warsaw after sunset");
    CloudApiClient.WeatherDay tomorrow = w.daily.get(1);
    if (tomorrow.hours.size() != 24 || !"00:00".equals(tomorrow.hours.get(0).localTime)
        || !"23:00".equals(tomorrow.hours.get(23).localTime) || !tomorrow.hours.get(8).daylight
        || tomorrow.hours.get(16).daylight || !"08:00".equals(tomorrow.sunrise))
      throw new AssertionError("Wrong day boundary, sunrise or sunset");
    if (!w.fresh(w.updatedAt + 899_999L) || w.fresh(w.updatedAt + 900_000L) || w.fresh(w.updatedAt - 1))
      throw new AssertionError("Unexpected refresh boundary");
    root.put("updatedAt", "2026-12-13T14:59:00Z");
    if (CloudApiClient.parseWeather(root).fresh(java.time.Instant.parse("2026-12-13T15:00:00Z").toEpochMilli()))
      throw new AssertionError("Refresh at hour rollover");
    java.time.Instant now = java.time.Instant.now();
    root.put("status", "stale").put("updatedAt", now.minusSeconds(90000).toString());
    if (CloudApiClient.parseWeather(root) != null) throw new AssertionError("Cache older than one day");
    root.put("updatedAt", now.minusSeconds(900).toString());
    data.getJSONObject("current").put("at", now.minusSeconds(900).toString());
    data.put("daily", new JSONArray().put(new JSONObject().put("date", "2000-01-01")));
    data.put("hourly", new JSONArray().put(hours.getJSONObject(0).put("at", now.minusSeconds(120).toString()))
        .put(hours.getJSONObject(1).put("at", now.plusSeconds(1800).toString())));
    w = CloudApiClient.parseWeather(root);
    if (w == null || !w.stale || w.fresh(w.updatedAt) || !w.daily.isEmpty() || w.hourly.size() != 1)
      throw new AssertionError("Stale forecast must skip previous days and hours");
    System.out.println("Local hourly forecast, midnight, daylight and offline cache passed");
  }
}
