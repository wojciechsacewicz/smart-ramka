package app.smartramka;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class LocalSettingsSchema {
  static final int SCHEMA_VERSION = 2;
  static final int MAX_SETTINGS_BYTES = 2 * 1024 * 1024;
  static final int MAX_PHOTOS_PER_SLIDE = 3;
  static final int MAX_MEMBERS = 16;
  static final int MAX_MEMBER_NAME = 40;
  static final int SHORTCUTS_COUNT = 4;
  static final int MAX_SHORTCUT_LENGTH = 40;
  static final int NOTE_MAX_TEXT = 160;
  static final int NOTE_MAX_DRAWING = 120000;
  static final int MAX_ERROR_CODE_LENGTH = 80;
  static final long MIN_UUID_JSON_BYTES = 38L;

  private static final Pattern UUID_PATTERN =
      Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
  private static final Pattern ISO_INSTANT_PATTERN =
      Pattern.compile("^(\\d{4})-(\\d{2})-(\\d{2})[Tt](\\d{2}):(\\d{2}):(\\d{2})(?:\\.\\d{1,9})?(?:[Zz]|([+-])(\\d{2}):(\\d{2}))$");

  private static final Set<String> VALID_TIMEZONES =
      Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(TimeZone.getAvailableIDs())));
  private static final Set<String> FORBIDDEN_MEMBER_NAMES =
      Collections.unmodifiableSet(new HashSet<String>(Arrays.asList("__proto__", "constructor", "prototype")));

  private static final Set<String> FULL_KEYS = setOf(
      "schemaVersion", "revision", "weatherLocation", "members", "household",
      "display", "slideshowEditor", "nativeDisplay", "sessionExpiresAt");
  private static final Set<String> PATCH_KEYS = setOf(
      "expectedRevision", "weatherLocation", "members", "household", "display", "slideshowEditor");
  private static final Set<String> LOCATION_KEYS = setOf("label", "latitude", "longitude", "timezone");
  private static final Set<String> HOUSEHOLD_KEYS = setOf("language", "shortcuts");
  private static final Set<String> DISPLAY_KEYS = setOf("sleep", "screensaver");
  private static final Set<String> SLEEP_KEYS = setOf("enabled", "startMinute", "endMinute", "timezone");
  private static final Set<String> SCREENSAVER_KEYS = setOf(
      "enabled", "idleMinutes", "background", "clock", "winterTheme", "note");
  private static final Set<String> CLOCK_KEYS = setOf("x", "y", "scale", "color", "showDate");
  private static final Set<String> NOTE_KEYS = setOf("text", "drawing", "expiresAt");
  private static final Set<String> PALETTE_BG_KEYS = setOf("kind", "palette");
  private static final Set<String> IMAGE_BG_KEYS = setOf("kind", "assetId");
  private static final Set<String> SLIDESHOW_BG_KEYS = setOf(
      "kind", "assetIds", "intervalSeconds", "fit", "transition");
  private static final Set<String> TRANSITION_KEYS = setOf("kind", "durationMs");
  private static final Set<String> EDITOR_KEYS = setOf("renderVersion", "sourceAssetIds", "slides");
  private static final Set<String> EDITOR_SLIDE_KEYS = setOf("sources", "assetId", "fit", "background");
  private static final Set<String> NATIVE_DISPLAY_KEYS = setOf("appliedRevision", "acknowledgedAt", "errorCode");

  private LocalSettingsSchema() {}

  static boolean isValidAssetId(String id) {
    return id != null && UUID_PATTERN.matcher(id).matches();
  }

  static boolean isValidTimezone(String tz) {
    return tz != null && tz.length() >= 1 && tz.length() <= 80 && VALID_TIMEZONES.contains(tz);
  }

  static boolean isValidIsoInstant(String value) {
    if (value == null || value.length() > 64) return false;
    Matcher m = ISO_INSTANT_PATTERN.matcher(value);
    if (!m.matches()) return false;
    try {
      int year = Integer.parseInt(m.group(1));
      int month = Integer.parseInt(m.group(2));
      int day = Integer.parseInt(m.group(3));
      int hour = Integer.parseInt(m.group(4));
      int minute = Integer.parseInt(m.group(5));
      int second = Integer.parseInt(m.group(6));
      if (month < 1 || month > 12 || hour < 0 || hour > 23 || minute < 0 || minute > 59 || second < 0 || second > 59) {
        return false;
      }
      if (m.group(7) != null) {
        int offH = Integer.parseInt(m.group(8));
        int offM = Integer.parseInt(m.group(9));
        if (offH < 0 || offH > 23 || offM < 0 || offM > 59) return false;
      }
      Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
      cal.setLenient(false);
      cal.clear();
      cal.set(year, month - 1, day, hour, minute, second);
      cal.getTimeInMillis();
      return true;
    } catch (RuntimeException e) {
      return false;
    }
  }

  static JSONObject defaults() {
    try {
      JSONObject weatherLocation = new JSONObject()
          .put("label", "Warsaw")
          .put("latitude", 52.2297)
          .put("longitude", 21.0122)
          .put("timezone", "Europe/Warsaw");
      JSONObject sleep = new JSONObject()
          .put("enabled", true)
          .put("startMinute", 1320)
          .put("endMinute", 420)
          .put("timezone", "Europe/Warsaw");
      JSONObject background = new JSONObject()
          .put("kind", "palette")
          .put("palette", "dark");
      JSONObject clock = new JSONObject()
          .put("x", 18)
          .put("y", 82)
          .put("scale", 1)
          .put("color", "light")
          .put("showDate", true);
      JSONObject screensaver = new JSONObject()
          .put("enabled", true)
          .put("idleMinutes", 1)
          .put("background", background)
          .put("clock", clock);
      JSONObject display = new JSONObject()
          .put("sleep", sleep)
          .put("screensaver", screensaver);
      JSONObject nativeDisplay = defaultNativeDisplay();
      return new JSONObject()
          .put("schemaVersion", SCHEMA_VERSION)
          .put("revision", 0)
          .put("weatherLocation", weatherLocation)
          .put("display", display)
          .put("slideshowEditor", JSONObject.NULL)
          .put("nativeDisplay", nativeDisplay)
          .put("sessionExpiresAt", JSONObject.NULL);
    } catch (JSONException e) {
      throw new AssertionError(e);
    }
  }

  private static JSONObject defaultNativeDisplay() throws JSONException {
    return new JSONObject()
        .put("appliedRevision", JSONObject.NULL)
        .put("acknowledgedAt", JSONObject.NULL)
        .put("errorCode", JSONObject.NULL);
  }

  static JSONObject deepCopy(JSONObject value) {
    try {
      return new JSONObject(value.toString());
    } catch (JSONException e) {
      throw new AssertionError(e);
    }
  }

  static JSONObject parseFullSettings(String json) throws LocalStore.ValidationException {
    if (json == null) throw invalid("Missing settings");
    if (json.getBytes(StandardCharsets.UTF_8).length > MAX_SETTINGS_BYTES) {
      throw new LocalStore.ValidationException("body_too_large", "Settings exceed maximum size");
    }
    try {
      JSONObject raw = new JSONObject(json);
      return normalizeFullSettings(raw);
    } catch (JSONException e) {
      throw invalid("Malformed settings JSON: " + e.getMessage());
    }
  }

  static JSONObject normalizeFullSettings(JSONObject raw) throws LocalStore.ValidationException {
    try {
      checkAllowedKeys(raw, FULL_KEYS, "settings");
      int schemaVersion = requireInt(raw, "schemaVersion");
      if (schemaVersion != SCHEMA_VERSION) throw invalid("Unsupported schemaVersion");
      int revision = requireInt(raw, "revision");
      if (revision < 0) throw invalid("Negative revision");
      JSONObject weatherLocation = validateWeatherLocation(requireObject(raw, "weatherLocation"));
      JSONObject display = validateDisplay(requireObject(raw, "display"));
      JSONArray members = raw.has("members") ? validateMembers(requireArray(raw, "members")) : null;
      JSONObject household = raw.has("household") ? validateHousehold(requireObject(raw, "household")) : null;
      JSONObject slideshowEditor = null;
      if (raw.has("slideshowEditor") && !raw.isNull("slideshowEditor")) {
        slideshowEditor = validateSlideshowEditor(requireObject(raw, "slideshowEditor"));
      }
      validateSlideshowConsistency(display, slideshowEditor);
      JSONObject nativeDisplay = raw.has("nativeDisplay")
          ? validateNativeDisplay(requireObject(raw, "nativeDisplay"))
          : defaultNativeDisplay();
      Object sessionExpiresAt = JSONObject.NULL;
      if (raw.has("sessionExpiresAt") && !raw.isNull("sessionExpiresAt")) {
        String ts = requireString(raw, "sessionExpiresAt");
        if (!isValidIsoInstant(ts)) throw invalid("Invalid sessionExpiresAt");
        sessionExpiresAt = ts;
      }

      JSONObject out = new JSONObject();
      out.put("schemaVersion", SCHEMA_VERSION);
      out.put("revision", revision);
      out.put("weatherLocation", weatherLocation);
      if (members != null) out.put("members", members);
      if (household != null) out.put("household", household);
      out.put("display", display);
      out.put("slideshowEditor", slideshowEditor == null ? JSONObject.NULL : slideshowEditor);
      out.put("nativeDisplay", nativeDisplay);
      out.put("sessionExpiresAt", sessionExpiresAt);
      return out;
    } catch (JSONException e) {
      throw invalid("Invalid settings structure: " + e.getMessage());
    }
  }

  static JSONObject applyPatch(JSONObject current, JSONObject patch) throws IOException {
    if (patch == null) throw invalid("Missing settings patch");
    try {
      checkAllowedKeys(patch, PATCH_KEYS, "settingsPatch");
      int expectedRevision = requireInt(patch, "expectedRevision");
      if (expectedRevision < 0) throw invalid("Invalid expectedRevision");

      JSONObject nextLocation = patch.has("weatherLocation")
          ? validateWeatherLocation(requireObject(patch, "weatherLocation"))
          : deepCopy(current.getJSONObject("weatherLocation"));
      JSONArray nextMembers = patch.has("members")
          ? validateMembers(requireArray(patch, "members"))
          : (current.has("members") && !current.isNull("members")
              ? new JSONArray(current.getJSONArray("members").toString()) : null);
      JSONObject nextHousehold = patch.has("household")
          ? validateHousehold(requireObject(patch, "household"))
          : (current.has("household") && !current.isNull("household")
              ? deepCopy(current.getJSONObject("household")) : null);
      JSONObject nextDisplay = patch.has("display")
          ? validateDisplay(requireObject(patch, "display"))
          : deepCopy(current.getJSONObject("display"));
      JSONObject nextEditor;
      if (patch.has("slideshowEditor")) {
        nextEditor = patch.isNull("slideshowEditor")
            ? null
            : validateSlideshowEditor(requireObject(patch, "slideshowEditor"));
      } else {
        nextEditor = current.has("slideshowEditor") && !current.isNull("slideshowEditor")
            ? deepCopy(current.getJSONObject("slideshowEditor"))
            : null;
      }

      int currentRevision = current.getInt("revision");
      if (expectedRevision != currentRevision) {
        throw new LocalStore.Conflict(expectedRevision, currentRevision);
      }
      if (currentRevision == Integer.MAX_VALUE) {
        throw invalid("Revision overflow");
      }

      if (nextHousehold != null) {
        nextDisplay.getJSONObject("sleep").put("timezone", nextLocation.getString("timezone"));
      }
      validateSlideshowConsistency(nextDisplay, nextEditor);

      JSONObject out = new JSONObject();
      out.put("schemaVersion", SCHEMA_VERSION);
      out.put("revision", currentRevision + 1);
      out.put("weatherLocation", nextLocation);
      if (nextMembers != null) out.put("members", nextMembers);
      if (nextHousehold != null) out.put("household", nextHousehold);
      out.put("display", nextDisplay);
      out.put("slideshowEditor", nextEditor == null ? JSONObject.NULL : nextEditor);
      out.put("nativeDisplay", current.has("nativeDisplay") && !current.isNull("nativeDisplay")
          ? deepCopy(current.getJSONObject("nativeDisplay")) : defaultNativeDisplay());
      out.put("sessionExpiresAt", current.has("sessionExpiresAt")
          ? current.get("sessionExpiresAt") : JSONObject.NULL);

      if (out.toString().getBytes(StandardCharsets.UTF_8).length > MAX_SETTINGS_BYTES) {
        throw new LocalStore.ValidationException("body_too_large", "Resulting settings exceed maximum size");
      }
      return out;
    } catch (JSONException e) {
      throw invalid("Invalid settings patch: " + e.getMessage());
    }
  }

  static Set<String> retainedAssetIds(JSONObject settings) {
    Set<String> ids = new LinkedHashSet<String>();
    ids.addAll(playbackAssetIds(settings));
    try {
      if (settings.has("slideshowEditor") && !settings.isNull("slideshowEditor")) {
        JSONObject editor = settings.getJSONObject("slideshowEditor");
        JSONArray sources = editor.optJSONArray("sourceAssetIds");
        if (sources != null) {
          for (int i = 0; i < sources.length(); i++) {
            String id = sources.getString(i);
            if (isValidAssetId(id)) ids.add(id);
          }
        }
        JSONArray slides = editor.optJSONArray("slides");
        if (slides != null) {
          for (int i = 0; i < slides.length(); i++) {
            String id = slides.getJSONObject(i).getString("assetId");
            if (isValidAssetId(id)) ids.add(id);
          }
        }
      }
    } catch (JSONException e) {
      throw new AssertionError(e);
    }
    return ids;
  }

  static Set<String> playbackAssetIds(JSONObject settings) {
    Set<String> ids = new LinkedHashSet<String>();
    try {
      JSONObject display = settings.optJSONObject("display");
      if (display == null) return ids;
      JSONObject screensaver = display.optJSONObject("screensaver");
      if (screensaver == null) return ids;
      JSONObject bg = screensaver.optJSONObject("background");
      if (bg == null) return ids;
      String kind = bg.optString("kind", "");
      if ("image".equals(kind)) {
        String id = bg.getString("assetId");
        if (isValidAssetId(id)) ids.add(id);
      } else if ("slideshow".equals(kind)) {
        JSONArray arr = bg.getJSONArray("assetIds");
        for (int i = 0; i < arr.length(); i++) {
          String id = arr.getString(i);
          if (isValidAssetId(id)) ids.add(id);
        }
      }
    } catch (JSONException e) {
      throw new AssertionError(e);
    }
    return ids;
  }

  private static JSONObject validateWeatherLocation(JSONObject raw) throws JSONException, LocalStore.ValidationException {
    checkAllowedKeys(raw, LOCATION_KEYS, "weatherLocation");
    String label = requireString(raw, "label").trim();
    if (label.isEmpty() || label.length() > 80) throw invalid("weatherLocation.label");
    double lat = requireFiniteDouble(raw, "latitude");
    double lon = requireFiniteDouble(raw, "longitude");
    if (lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) throw invalid("weatherLocation coordinates");
    String tz = requireString(raw, "timezone");
    if (!isValidTimezone(tz)) throw invalid("weatherLocation.timezone");
    return new JSONObject()
        .put("label", label)
        .put("latitude", lat)
        .put("longitude", lon)
        .put("timezone", tz);
  }

  private static JSONArray validateMembers(JSONArray raw) throws JSONException, LocalStore.ValidationException {
    if (raw.length() > MAX_MEMBERS) throw invalid("members length");
    JSONArray out = new JSONArray();
    Set<String> seen = new HashSet<String>();
    for (int i = 0; i < raw.length(); i++) {
      Object item = raw.get(i);
      if (!(item instanceof String)) throw invalid("members item");
      String name = ((String) item).trim();
      if (name.isEmpty() || name.length() > MAX_MEMBER_NAME || FORBIDDEN_MEMBER_NAMES.contains(name) || !seen.add(name)) {
        throw invalid("members item");
      }
      out.put(name);
    }
    return out;
  }

  private static JSONObject validateHousehold(JSONObject raw) throws JSONException, LocalStore.ValidationException {
    checkAllowedKeys(raw, HOUSEHOLD_KEYS, "household");
    String language = requireString(raw, "language");
    if (!"pl".equals(language) && !"en".equals(language)) throw invalid("household.language");
    JSONObject out = new JSONObject().put("language", language);
    if (raw.has("shortcuts")) {
      JSONArray shortcuts = requireArray(raw, "shortcuts");
      if (shortcuts.length() != SHORTCUTS_COUNT) throw invalid("household.shortcuts length");
      JSONArray clean = new JSONArray();
      for (int i = 0; i < SHORTCUTS_COUNT; i++) {
        Object item = shortcuts.get(i);
        if (!(item instanceof String)) throw invalid("household.shortcuts item");
        String value = ((String) item).trim();
        if (value.isEmpty() || value.length() > MAX_SHORTCUT_LENGTH) throw invalid("household.shortcuts item");
        clean.put(value);
      }
      out.put("shortcuts", clean);
    }
    return out;
  }

  private static JSONObject validateDisplay(JSONObject raw) throws JSONException, LocalStore.ValidationException {
    checkAllowedKeys(raw, DISPLAY_KEYS, "display");
    JSONObject sleep = validateSleep(requireObject(raw, "sleep"));
    JSONObject screensaver = validateScreensaver(requireObject(raw, "screensaver"));
    return new JSONObject().put("sleep", sleep).put("screensaver", screensaver);
  }

  private static JSONObject validateSleep(JSONObject raw) throws JSONException, LocalStore.ValidationException {
    checkAllowedKeys(raw, SLEEP_KEYS, "sleep");
    boolean enabled = requireBoolean(raw, "enabled");
    int startMinute = requireInt(raw, "startMinute");
    int endMinute = requireInt(raw, "endMinute");
    String timezone = requireString(raw, "timezone");
    if (startMinute < 0 || startMinute > 1439 || endMinute < 0 || endMinute > 1439
        || (enabled && startMinute == endMinute) || !isValidTimezone(timezone)) {
      throw invalid("sleep values");
    }
    return new JSONObject()
        .put("enabled", enabled)
        .put("startMinute", startMinute)
        .put("endMinute", endMinute)
        .put("timezone", timezone);
  }

  private static JSONObject validateScreensaver(JSONObject raw) throws JSONException, LocalStore.ValidationException {
    checkAllowedKeys(raw, SCREENSAVER_KEYS, "screensaver");
    boolean enabled = requireBoolean(raw, "enabled");
    int idleMinutes = requireInt(raw, "idleMinutes");
    if (idleMinutes < 1 || idleMinutes > 5) throw invalid("screensaver.idleMinutes");
    JSONObject background = validateBackground(requireObject(raw, "background"));
    JSONObject out = new JSONObject()
        .put("enabled", enabled)
        .put("idleMinutes", idleMinutes)
        .put("background", background);
    if (raw.has("clock")) {
      out.put("clock", validateClock(requireObject(raw, "clock")));
    }
    if (raw.has("winterTheme")) {
      String winter = requireString(raw, "winterTheme");
      if (!"auto".equals(winter) && !"on".equals(winter) && !"off".equals(winter)) {
        throw invalid("screensaver.winterTheme");
      }
      out.put("winterTheme", winter);
    }
    if (raw.has("note")) {
      if (raw.isNull("note")) {
        out.put("note", JSONObject.NULL);
      } else {
        out.put("note", validateNote(requireObject(raw, "note")));
      }
    }
    return out;
  }

  private static JSONObject validateBackground(JSONObject raw) throws JSONException, LocalStore.ValidationException {
    String kind = requireString(raw, "kind");
    if ("palette".equals(kind)) {
      checkAllowedKeys(raw, PALETTE_BG_KEYS, "background");
      String palette = requireString(raw, "palette");
      if (!"neutral".equals(palette) && !"warm".equals(palette) && !"dark".equals(palette)) {
        throw invalid("background.palette");
      }
      return new JSONObject().put("kind", "palette").put("palette", palette);
    }
    if ("image".equals(kind)) {
      checkAllowedKeys(raw, IMAGE_BG_KEYS, "background");
      String assetId = requireString(raw, "assetId");
      if (!isValidAssetId(assetId)) throw invalid("background.assetId");
      return new JSONObject().put("kind", "image").put("assetId", assetId);
    }
    if ("slideshow".equals(kind)) {
      checkAllowedKeys(raw, SLIDESHOW_BG_KEYS, "background");
      JSONArray assetIds = requireArray(raw, "assetIds");
      if (assetIds.length() < 1) {
        throw invalid("background.assetIds length");
      }
      if ((long) assetIds.length() * MIN_UUID_JSON_BYTES > MAX_SETTINGS_BYTES) {
        throw new LocalStore.ValidationException("body_too_large", "Settings exceed maximum size");
      }
      JSONArray cleanIds = new JSONArray();
      Set<String> seen = new HashSet<String>();
      for (int i = 0; i < assetIds.length(); i++) {
        Object item = assetIds.get(i);
        if (!(item instanceof String)) throw invalid("background.assetIds item");
        String id = (String) item;
        if (!isValidAssetId(id) || !seen.add(id)) throw invalid("background.assetIds item");
        cleanIds.put(id);
      }
      int intervalSeconds = requireInt(raw, "intervalSeconds");
      if (intervalSeconds < 5 || intervalSeconds > 86400) throw invalid("background.intervalSeconds");
      String fit = requireString(raw, "fit");
      if (!"contain".equals(fit) && !"cover".equals(fit)) throw invalid("background.fit");
      JSONObject out = new JSONObject()
          .put("kind", "slideshow")
          .put("assetIds", cleanIds)
          .put("intervalSeconds", intervalSeconds)
          .put("fit", fit);
      if (raw.has("transition")) {
        JSONObject tr = requireObject(raw, "transition");
        checkAllowedKeys(tr, TRANSITION_KEYS, "background.transition");
        String trKind = requireString(tr, "kind");
        int durationMs = requireInt(tr, "durationMs");
        if ((!"fade".equals(trKind) && !"slide".equals(trKind) && !"none".equals(trKind))
            || durationMs < 100 || durationMs > 3000) {
          throw invalid("background.transition");
        }
        out.put("transition", new JSONObject().put("kind", trKind).put("durationMs", durationMs));
      }
      return out;
    }
    throw invalid("background.kind");
  }

  private static JSONObject validateClock(JSONObject raw) throws JSONException, LocalStore.ValidationException {
    checkAllowedKeys(raw, CLOCK_KEYS, "clock");
    double x = requireFiniteDouble(raw, "x");
    double y = requireFiniteDouble(raw, "y");
    double scale = requireFiniteDouble(raw, "scale");
    String color = requireString(raw, "color");
    boolean showDate = requireBoolean(raw, "showDate");
    if (x < 0.0 || x > 100.0 || y < 0.0 || y > 100.0 || scale < 0.7 || scale > 1.6
        || (!"light".equals(color) && !"dark".equals(color))) {
      throw invalid("clock values");
    }
    return new JSONObject()
        .put("x", x)
        .put("y", y)
        .put("scale", scale)
        .put("color", color)
        .put("showDate", showDate);
  }

  private static JSONObject validateNote(JSONObject raw) throws JSONException, LocalStore.ValidationException {
    checkAllowedKeys(raw, NOTE_KEYS, "note");
    if (!raw.has("expiresAt")) throw invalid("note.expiresAt missing");
    Object expiresAt = JSONObject.NULL;
    if (!raw.isNull("expiresAt")) {
      String ts = requireString(raw, "expiresAt");
      if (!isValidIsoInstant(ts)) throw invalid("note.expiresAt");
      expiresAt = ts;
    }
    String text = null;
    if (raw.has("text")) {
      text = requireString(raw, "text").trim();
      if (text.length() > NOTE_MAX_TEXT) throw invalid("note.text length");
    }
    String drawing = null;
    if (raw.has("drawing")) {
      drawing = requireString(raw, "drawing");
      if (!DrawingLimits.validDrawing(drawing)) throw invalid("Invalid note.drawing");
    }
    boolean hasText = text != null && !text.isEmpty();
    boolean hasDrawing = drawing != null;
    if (!hasText && !hasDrawing) throw invalid("Empty note");

    JSONObject out = new JSONObject();
    if (text != null) out.put("text", text);
    if (drawing != null) out.put("drawing", drawing);
    out.put("expiresAt", expiresAt);
    return out;
  }

  private static JSONObject validateSlideshowEditor(JSONObject raw) throws JSONException, LocalStore.ValidationException {
    checkAllowedKeys(raw, EDITOR_KEYS, "slideshowEditor");
    JSONObject out = new JSONObject();
    if (raw.has("renderVersion")) {
      int renderVersion = requireInt(raw, "renderVersion");
      if (renderVersion != 2) throw invalid("slideshowEditor.renderVersion");
      out.put("renderVersion", 2);
    }
    JSONArray sourceAssetIds = requireArray(raw, "sourceAssetIds");
    JSONArray slides = requireArray(raw, "slides");
    if (((long) sourceAssetIds.length() + (long) slides.length()) * MIN_UUID_JSON_BYTES > MAX_SETTINGS_BYTES) {
      throw new LocalStore.ValidationException("body_too_large", "Settings exceed maximum size");
    }
    JSONArray cleanSources = new JSONArray();
    Set<String> seenSources = new HashSet<String>();
    for (int i = 0; i < sourceAssetIds.length(); i++) {
      Object item = sourceAssetIds.get(i);
      if (!(item instanceof String)) throw invalid("slideshowEditor.sourceAssetIds item");
      String id = (String) item;
      if (!isValidAssetId(id) || !seenSources.add(id)) throw invalid("slideshowEditor.sourceAssetIds item");
      cleanSources.put(id);
    }
    JSONArray cleanSlides = new JSONArray();
    Set<String> seenSlideAssets = new HashSet<String>();
    int sourceCount = cleanSources.length();
    for (int i = 0; i < slides.length(); i++) {
      Object item = slides.get(i);
      if (!(item instanceof JSONObject)) throw invalid("slideshowEditor.slides item");
      JSONObject slide = (JSONObject) item;
      checkAllowedKeys(slide, EDITOR_SLIDE_KEYS, "slideshowEditor.slide");
      JSONArray srcIdx = requireArray(slide, "sources");
      if (srcIdx.length() < 1 || srcIdx.length() > MAX_PHOTOS_PER_SLIDE) {
        throw invalid("slideshowEditor.slide.sources length");
      }
      JSONArray cleanIdx = new JSONArray();
      Set<Integer> seenIdx = new HashSet<Integer>();
      for (int j = 0; j < srcIdx.length(); j++) {
        int idx = toExactInt(srcIdx.get(j), "slideshowEditor.slide.sources");
        if (idx < 0 || idx >= sourceCount || !seenIdx.add(idx)) {
          throw invalid("slideshowEditor.slide.sources index");
        }
        cleanIdx.put(idx);
      }
      String assetId = requireString(slide, "assetId");
      if (!isValidAssetId(assetId) || !seenSlideAssets.add(assetId)) {
        throw invalid("slideshowEditor.slide.assetId");
      }
      String fit = requireString(slide, "fit");
      if (!"contain".equals(fit) && !"cover".equals(fit)) throw invalid("slideshowEditor.slide.fit");
      String background = requireString(slide, "background");
      if (!"blur".equals(background) && !"black".equals(background)) {
        throw invalid("slideshowEditor.slide.background");
      }
      cleanSlides.put(new JSONObject()
          .put("sources", cleanIdx)
          .put("assetId", assetId)
          .put("fit", fit)
          .put("background", background));
    }
    out.put("sourceAssetIds", cleanSources);
    out.put("slides", cleanSlides);
    return out;
  }

  private static JSONObject validateNativeDisplay(JSONObject raw) throws JSONException, LocalStore.ValidationException {
    checkAllowedKeys(raw, NATIVE_DISPLAY_KEYS, "nativeDisplay");
    Object appliedRevision = JSONObject.NULL;
    if (raw.has("appliedRevision") && !raw.isNull("appliedRevision")) {
      int rev = requireInt(raw, "appliedRevision");
      if (rev < 0) throw invalid("nativeDisplay.appliedRevision");
      appliedRevision = rev;
    }
    Object acknowledgedAt = JSONObject.NULL;
    if (raw.has("acknowledgedAt") && !raw.isNull("acknowledgedAt")) {
      String ts = requireString(raw, "acknowledgedAt");
      if (!isValidIsoInstant(ts)) throw invalid("nativeDisplay.acknowledgedAt");
      acknowledgedAt = ts;
    }
    Object errorCode = JSONObject.NULL;
    if (raw.has("errorCode") && !raw.isNull("errorCode")) {
      String err = requireString(raw, "errorCode");
      if (err.length() > MAX_ERROR_CODE_LENGTH) throw invalid("nativeDisplay.errorCode");
      errorCode = err;
    }
    return new JSONObject()
        .put("appliedRevision", appliedRevision)
        .put("acknowledgedAt", acknowledgedAt)
        .put("errorCode", errorCode);
  }

  private static void validateSlideshowConsistency(JSONObject display, JSONObject slideshowEditor)
      throws JSONException, LocalStore.ValidationException {
    if (slideshowEditor == null) return;
    JSONObject bg = display.getJSONObject("screensaver").getJSONObject("background");
    if (!"slideshow".equals(bg.getString("kind"))) return;
    JSONArray bgIds = bg.getJSONArray("assetIds");
    JSONArray slides = slideshowEditor.getJSONArray("slides");
    if (bgIds.length() != slides.length()) {
      throw new LocalStore.ValidationException("slideshow_mismatch", "Slideshow slides do not match background assetIds");
    }
    for (int i = 0; i < bgIds.length(); i++) {
      if (!bgIds.getString(i).equals(slides.getJSONObject(i).getString("assetId"))) {
        throw new LocalStore.ValidationException("slideshow_mismatch", "Slideshow slide order does not match background assetIds");
      }
    }
  }

  private static void checkAllowedKeys(JSONObject obj, Set<String> allowed, String ctx)
      throws LocalStore.ValidationException {
    Iterator<String> it = obj.keys();
    while (it.hasNext()) {
      String key = it.next();
      if (!allowed.contains(key)) {
        throw invalid("Unexpected key " + ctx + "." + key);
      }
    }
  }

  private static JSONObject requireObject(JSONObject obj, String key)
      throws JSONException, LocalStore.ValidationException {
    if (!obj.has(key) || obj.isNull(key)) throw invalid("Missing object " + key);
    Object item = obj.get(key);
    if (!(item instanceof JSONObject)) throw invalid("Expected object " + key);
    return (JSONObject) item;
  }

  private static JSONArray requireArray(JSONObject obj, String key)
      throws JSONException, LocalStore.ValidationException {
    if (!obj.has(key) || obj.isNull(key)) throw invalid("Missing array " + key);
    Object item = obj.get(key);
    if (!(item instanceof JSONArray)) throw invalid("Expected array " + key);
    return (JSONArray) item;
  }

  private static String requireString(JSONObject obj, String key)
      throws JSONException, LocalStore.ValidationException {
    if (!obj.has(key) || obj.isNull(key)) throw invalid("Missing string " + key);
    Object item = obj.get(key);
    if (!(item instanceof String)) throw invalid("Expected string " + key);
    return (String) item;
  }

  private static boolean requireBoolean(JSONObject obj, String key)
      throws JSONException, LocalStore.ValidationException {
    if (!obj.has(key) || obj.isNull(key)) throw invalid("Missing boolean " + key);
    Object item = obj.get(key);
    if (!(item instanceof Boolean)) throw invalid("Expected boolean " + key);
    return ((Boolean) item).booleanValue();
  }

  private static double requireFiniteDouble(JSONObject obj, String key)
      throws JSONException, LocalStore.ValidationException {
    if (!obj.has(key) || obj.isNull(key)) throw invalid("Missing number " + key);
    Object item = obj.get(key);
    if (!(item instanceof Number)) throw invalid("Expected number " + key);
    double d = ((Number) item).doubleValue();
    if (Double.isNaN(d) || Double.isInfinite(d)) throw invalid("Non-finite number " + key);
    return d;
  }

  private static int requireInt(JSONObject obj, String key)
      throws JSONException, LocalStore.ValidationException {
    if (!obj.has(key) || obj.isNull(key)) throw invalid("Missing integer " + key);
    return toExactInt(obj.get(key), key);
  }

  private static int toExactInt(Object item, String key) throws LocalStore.ValidationException {
    if (!(item instanceof Number)) throw invalid("Expected integer " + key);
    if (item instanceof Integer) return ((Integer) item).intValue();
    if (item instanceof Long) {
      long v = ((Long) item).longValue();
      if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) throw invalid("Integer overflow " + key);
      return (int) v;
    }
    double d = ((Number) item).doubleValue();
    if (Double.isNaN(d) || Double.isInfinite(d) || d != Math.rint(d)
        || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
      throw invalid("Non-integer " + key);
    }
    return (int) d;
  }

  private static LocalStore.ValidationException invalid(String detail) {
    return new LocalStore.ValidationException("invalid_input", detail);
  }

  private static Set<String> setOf(String... keys) {
    return Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(keys)));
  }
}
