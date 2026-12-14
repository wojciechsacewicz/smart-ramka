package app.smartramka;

import org.json.JSONException;

public final class DisplayPreferencesTest {
  private static final String VALID = "{\"sleep\":{\"enabled\":true,\"startMinute\":0,\"endMinute\":420,\"timezone\":\"Europe/Warsaw\"},\"screensaver\":{\"enabled\":true,\"idleMinutes\":5,\"background\":{\"kind\":\"palette\",\"palette\":\"neutral\"}}}";
  private static int assertions;
  private static void check(boolean value) { assertions++; if (!value) throw new AssertionError(); }
  private static void rejects(String json) throws Exception {
    try { DisplayPreferences.parse(json); throw new AssertionError("Accepted invalid display settings"); }
    catch (JSONException expected) { assertions++; }
  }
  public static void main(String[] args) throws Exception {
    org.json.JSONObject cloud = new org.json.JSONObject(VALID);
    cloud.getJSONObject("screensaver").put("winterTheme", "on").put("note", new org.json.JSONObject().put("drawing", new String(new char[15000])));
    check(DisplayPreferences.fromCloud(cloud).endMinute == 420);
    check(cloud.getJSONObject("screensaver").has("note"));
    DisplayPreferences value = DisplayPreferences.parse(VALID);
    check(value.sleepEnabled && value.saverEnabled && value.idleMinutes == 5 && value.endMinute == 420);
    check(DisplayPreferences.parse(VALID.replace("\"enabled\":true,\"startMinute\":0,\"endMinute\":420", "\"enabled\":false,\"startMinute\":0,\"endMinute\":0")).startMinute == 0);
    check(DisplayPreferences.parse(VALID.replace("\"kind\":\"palette\",\"palette\":\"neutral\"", "\"kind\":\"image\",\"assetId\":\"2c60a919-bb31-4579-933e-44b4fe1e0b11\"")).saverEnabled);
    rejects(null); rejects("{}");
    rejects(VALID.replace("\"startMinute\":0", "\"startMinute\":-1"));
    rejects(VALID.replace("\"startMinute\":0", "\"startMinute\":1.5"));
    rejects(VALID.replace("\"endMinute\":420", "\"endMinute\":1440"));
    rejects(VALID.replace("\"endMinute\":420", "\"endMinute\":0"));
    DisplayPreferences.parse(VALID.replace("Europe/Warsaw", "Europe/London"));
    rejects(VALID.replace("Europe/Warsaw", "Invalid/City"));
    rejects(VALID.replace("\"enabled\":true", "\"enabled\":\"true\""));
    for (int minutes = 1; minutes <= 5; minutes++) {
      check(DisplayPreferences.parse(VALID.replace("\"idleMinutes\":5", "\"idleMinutes\":" + minutes)).idleMinutes == minutes);
    }
    for (String invalid : new String[] { "0", "6", "10", "15", "30", "2.5", "\"2\"" }) {
      rejects(VALID.replace("\"idleMinutes\":5", "\"idleMinutes\":" + invalid));
    }
    rejects(VALID.replace("neutral", "unknown"));
    rejects(VALID.replace("\"kind\":\"palette\",\"palette\":\"neutral\"", "\"kind\":\"image\",\"assetId\":\"https://example.com/background.jpg\""));
    rejects(VALID.replace("\"sleep\":", "\"unknown\":true,\"sleep\":"));
    rejects(VALID.replace("\"idleMinutes\":5", "\"extra\":true,\"idleMinutes\":5"));
    rejects(VALID.replace("\"palette\":\"neutral\"", "\"palette\":\"neutral\",\"extra\":true"));
    String withClock = VALID.replace("\"screensaver\":{", "\"screensaver\":{\"clock\":{\"x\":25.5,\"y\":70,\"scale\":1.25,\"color\":\"dark\",\"showDate\":false},");
    check(DisplayPreferences.parse(withClock).saverEnabled);
    for (String bad : new String[] {
      withClock.replace("\"x\":25.5", "\"x\":-1"), withClock.replace("\"x\":25.5", "\"x\":101"),
      withClock.replace("\"y\":70", "\"y\":100.1"), withClock.replace("\"scale\":1.25", "\"scale\":0.5"),
      withClock.replace("\"scale\":1.25", "\"scale\":1.7"), withClock.replace("\"color\":\"dark\"", "\"color\":\"blue\""),
      withClock.replace("\"showDate\":false", "\"showDate\":\"false\""),
      withClock.replace("\"showDate\":false", "\"showDate\":false,\"extra\":1"),
    }) rejects(bad);
    StringBuilder ids = new StringBuilder();
    for (int i = 0; i < PhotoLimits.MAX_SLIDES; i++) {
      if (i > 0) ids.append(',');
      ids.append('"').append(String.format("00000000-0000-4000-8000-%012d", i)).append('"');
    }
    String slideshow = VALID.replace("\"kind\":\"palette\",\"palette\":\"neutral\"", "\"kind\":\"slideshow\",\"assetIds\":[" + ids + "],\"intervalSeconds\":15,\"fit\":\"contain\"");
    check(slideshow.length() < PhotoLimits.MAX_NATIVE_DISPLAY_JSON_CHARS);
    check(DisplayPreferences.parse(slideshow).saverEnabled);
    check(DisplayPreferences.parse(slideshow.replace("contain", "cover").replace(":15,", ":60,")).saverEnabled);
    rejects(slideshow.replace(ids.toString(), ""));
    rejects(slideshow.replace(ids.toString(), ids + ",\"00000000-0000-4000-8000-000000000200\""));
    rejects(slideshow.replace("000000000001", "000000000000"));
    rejects(slideshow.replace("\"intervalSeconds\":15", "\"intervalSeconds\":1"));
    rejects(slideshow.replace("contain", "stretch"));
    rejects(slideshow.replace("\"fit\":\"contain\"", "\"fit\":\"contain\",\"extra\":true"));
    for (String kind : new String[] { "fade", "slide", "none" }) {
      String transitioned = slideshow.replace("\"fit\":\"contain\"", "\"fit\":\"contain\",\"transition\":{\"kind\":\"" + kind + "\",\"durationMs\":100}");
      check(transitioned.length() < PhotoLimits.MAX_NATIVE_DISPLAY_JSON_CHARS);
      check(DisplayPreferences.parse(transitioned.replace("\"intervalSeconds\":15", "\"intervalSeconds\":3600")).saverEnabled);
      check(DisplayPreferences.parse(transitioned.replace("\"durationMs\":100", "\"durationMs\":3000")).saverEnabled);
      rejects(transitioned.replace("\"durationMs\":100", "\"durationMs\":99"));
      rejects(transitioned.replace("\"durationMs\":100", "\"durationMs\":3001"));
      rejects(transitioned.replace("\"durationMs\":100", "\"durationMs\":100.5"));
      rejects(transitioned.replace("\"kind\":\"" + kind + "\"", "\"kind\":\"spin\""));
    }
    check(DisplayPreferences.parse(slideshow.replace("\"intervalSeconds\":15", "\"intervalSeconds\":5")).saverEnabled);
    rejects(slideshow.replace("\"intervalSeconds\":15", "\"intervalSeconds\":86401"));
    rejects(slideshow + String.format("%" + PhotoLimits.MAX_NATIVE_DISPLAY_JSON_CHARS + "s", ""));
    System.out.println(assertions + " display schema assertions passed");
  }
}
