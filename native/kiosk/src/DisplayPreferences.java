package app.smartramka;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONObject;
import org.json.JSONException;
import org.json.JSONArray;
import java.util.HashSet;

final class DisplayPreferences {
  final boolean sleepEnabled, saverEnabled;
  final int startMinute, endMinute, idleMinutes;
  final String json, timezone;

  private DisplayPreferences(JSONObject value) throws JSONException {
    if (value.length() != 2) throw new JSONException("display fields");
    JSONObject sleep = value.getJSONObject("sleep"), saver = value.getJSONObject("screensaver");
    if (sleep.length() != 4 || (saver.length() != 3 && (saver.length() != 4 || !saver.has("clock")))) throw new JSONException("display fields");
    timezone = string(sleep, "timezone");
    sleepEnabled = bool(sleep, "enabled"); saverEnabled = bool(saver, "enabled");
    startMinute = integer(sleep, "startMinute"); endMinute = integer(sleep, "endMinute");
    idleMinutes = integer(saver, "idleMinutes");
    if (startMinute < 0 || startMinute > 1439 || endMinute < 0 || endMinute > 1439
        || (sleepEnabled && startMinute == endMinute) || (!"GMT".equals(timezone) && "GMT".equals(java.util.TimeZone.getTimeZone(timezone).getID()))
        || (idleMinutes < 1 || idleMinutes > 5))
      throw new JSONException("display values");
    if (saver.has("clock")) {
      JSONObject clock = saver.getJSONObject("clock");
      if (clock.length() != 5) throw new JSONException("clock fields");
      double x = number(clock, "x"), y = number(clock, "y"), scale = number(clock, "scale");
      String color = string(clock, "color");
      bool(clock, "showDate");
      if (x < 0 || x > 100 || y < 0 || y > 100 || scale < 0.7 || scale > 1.6
          || (!"light".equals(color) && !"dark".equals(color))) throw new JSONException("clock values");
    }
    JSONObject background = saver.getJSONObject("background");
    String kind = string(background, "kind");
    if ("palette".equals(kind)) {
      if (background.length() != 2) throw new JSONException("background fields");
      String palette = string(background, "palette");
      if (!"neutral".equals(palette) && !"warm".equals(palette) && !"dark".equals(palette)) throw new JSONException("palette");
    } else if ("image".equals(kind)) {
      if (background.length() != 2 || !assetId(string(background, "assetId"))) throw new JSONException("background");
    } else if ("slideshow".equals(kind)) {
      if (background.length() != 4 && background.length() != 5) throw new JSONException("background fields");
      JSONArray ids = background.getJSONArray("assetIds");
      if (ids.length() < 1 || ids.length() > PhotoLimits.MAX_SLIDES) throw new JSONException("assetIds");
      HashSet<String> unique = new HashSet<String>();
      for (int i = 0; i < ids.length(); i++) {
        Object id = ids.get(i);
        if (!(id instanceof String) || !assetId((String) id) || !unique.add((String) id)) throw new JSONException("assetIds");
      }
      int interval = integer(background, "intervalSeconds");
      if (interval < 5 || interval > 86400) throw new JSONException("intervalSeconds");
      if (background.has("transition")) {
        JSONObject transition = background.getJSONObject("transition");
        String transitionKind = string(transition, "kind");
        int duration = integer(transition, "durationMs");
        if (transition.length() != 2 || (!"fade".equals(transitionKind) && !"slide".equals(transitionKind) && !"none".equals(transitionKind)) || duration < 100 || duration > 3000) throw new JSONException("transition");
      } else if (background.length() != 4) throw new JSONException("background fields");
      String fit = string(background, "fit");
      if (!"contain".equals(fit) && !"cover".equals(fit)) throw new JSONException("fit");
    } else throw new JSONException("background");
    json = value.toString();
  }

  static DisplayPreferences fromCloud(JSONObject display) throws JSONException {
    JSONObject saver = new JSONObject(display.getJSONObject("screensaver").toString());
    saver.remove("note");
    saver.remove("winterTheme");
    return parse(new JSONObject().put("sleep", display.getJSONObject("sleep")).put("screensaver", saver).toString());
  }

  static DisplayPreferences parse(String json) throws JSONException {
    if (json == null || json.length() > PhotoLimits.MAX_NATIVE_DISPLAY_JSON_CHARS) throw new JSONException("display size");
    return new DisplayPreferences(new JSONObject(json));
  }

  boolean persist(Context context, int revision, FrameRegion region) {
    return context.getSharedPreferences("screen_schedule", 0).edit().putString("display_json", json)
        .putString("timezone", timezone).putString("region", region.json)
        .putInt("revision", revision).putBoolean("enabled", sleepEnabled)
        .putInt("start_minute", startMinute).putInt("end_minute", endMinute).commit();
  }

  private static boolean assetId(String value) { return value.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"); }
  private static String string(JSONObject value, String key) throws JSONException {
    Object item = value.get(key); if (!(item instanceof String)) throw new JSONException(key); return (String) item;
  }
  private static boolean bool(JSONObject value, String key) throws JSONException {
    Object item = value.get(key); if (!(item instanceof Boolean)) throw new JSONException(key); return (Boolean) item;
  }
  private static double number(JSONObject value, String key) throws JSONException {
    Object item = value.get(key);
    if (!(item instanceof Number)) throw new JSONException(key);
    double number = ((Number) item).doubleValue();
    if (Double.isNaN(number) || Double.isInfinite(number)) throw new JSONException(key);
    return number;
  }
  private static int integer(JSONObject value, String key) throws JSONException {
    Object item = value.get(key);
    if (!(item instanceof Number) || ((Number) item).doubleValue() != ((Number) item).intValue()) throw new JSONException(key);
    return ((Number) item).intValue();
  }
}
