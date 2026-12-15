package app.smartramka;

import java.util.Locale;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONException;

final class FrameRegion {
  static volatile FrameRegion current = new FrameRegion(new JSONObject());
  final boolean english;
  final TimeZone zone;
  final double latitude, longitude;
  final String json;
  private final String[] shortcuts = new String[4];

  FrameRegion(JSONObject config) {
    json = config.toString();
    english = "en".equals(config.optString("language"));
    zone = TimeZone.getTimeZone(config.optString("timezone", "Europe/Warsaw"));
    latitude = config.optDouble("latitude", 52.2297);
    longitude = config.optDouble("longitude", 21.0122);
    JSONArray values = config.optJSONArray("shortcuts");
    if (values != null && values.length() == 4) {
      for (int i = 0; i < 4; i++) shortcuts[i] = values.optString(i);
    }
  }

  static FrameRegion fromSettings(JSONObject root) throws JSONException {
    JSONObject household = root.optJSONObject("household");
    JSONObject config = household == null ? new JSONObject() : new JSONObject(household.toString());
    boolean needsSetup = root.has("needsSetup")
        ? root.optBoolean("needsSetup")
        : (root.optInt("revision", -1) == 0 && household == null);
    if (household == null && needsSetup && !"pl".equals(Locale.getDefault().getLanguage())) {
      config.put("language", "en");
    }
    JSONObject location = root.optJSONObject("weatherLocation");
    if (location == null) return new FrameRegion(config);
    config.put("timezone", location.getString("timezone"));
    config.put("latitude", location.getDouble("latitude"));
    config.put("longitude", location.getDouble("longitude"));
    return new FrameRegion(config);
  }

  String shortcut(int i, String fallback) {
    return shortcuts[i] == null ? fallback : shortcuts[i];
  }

  static String text(String pl, String en) {
    return current.english ? en : pl;
  }

  static Locale locale() {
    return current.english ? Locale.UK : new Locale("pl", "PL");
  }
}
