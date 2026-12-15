package app.smartramka;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

public final class LocalIntegrationTest {
  private static final byte[] MINIMAL_JPEG = new byte[] {
      (byte) 0xFF, (byte) 0xD8,
      (byte) 0xFF, (byte) 0xC0, 0x00, 0x0B, 0x08, 0x00, 0x10, 0x00, 0x10, 0x01, 0x01, 0x11, 0x00,
      (byte) 0xFF, (byte) 0xD9
  };

  public static void main(String[] args) throws Exception {
    Path temp = Files.createTempDirectory("smart-ramka-offline-it");
    try {
      testLocalStoreOfflineRoundTripAndLargeAlbum(temp.toFile());
      testLegacyTransitionSafety();
      System.out.println("LocalStore offline roundtrip, CAS conflict, >200 slides and transition safety passed");
    } finally {
      deleteRecursive(temp.toFile());
    }
  }

  private static void testLocalStoreOfflineRoundTripAndLargeAlbum(File root) throws Exception {
    LocalStore store = new LocalStore(new File(root, "local"));
    JSONObject initial = store.settings();
    FrameModels.SettingsData fresh = FrameModels.parseSettings(initial);
    if (fresh.revision != 0 || !fresh.needsSetup || !fresh.photoIds.isEmpty()) {
      throw new AssertionError("Fresh LocalStore must require setup");
    }

    JSONArray slideIds = new JSONArray();
    for (int i = 0; i < 220; i++) {
      slideIds.put(store.upload(MINIMAL_JPEG));
    }

    JSONObject display = new JSONObject(initial.getJSONObject("display").toString());
    display.getJSONObject("sleep").put("startMinute", 1380).put("endMinute", 450).put("timezone", "America/New_York");
    display.getJSONObject("screensaver")
        .put("winterTheme", "on")
        .put("background", new JSONObject()
            .put("kind", "slideshow")
            .put("assetIds", slideIds)
            .put("intervalSeconds", 30)
            .put("fit", "contain"));
    JSONObject setupPatch = new JSONObject()
        .put("expectedRevision", 0)
        .put("household", new JSONObject()
            .put("language", "en")
            .put("shortcuts", new JSONArray(Arrays.asList("Lunch", "Laundry", "Dishes", "Love"))))
        .put("weatherLocation", new JSONObject()
            .put("label", "New York, US")
            .put("latitude", 40.7128)
            .put("longitude", -74.006)
            .put("timezone", "America/New_York"))
        .put("display", display);

    JSONObject afterSetup = store.patch(setupPatch);
    FrameModels.SettingsData parsed = FrameModels.parseSettings(afterSetup);
    if (parsed.revision != 1 || parsed.needsSetup || parsed.photoIds.size() != 220
        || !parsed.fitContain || parsed.intervalMs != 30_000L
        || !parsed.region.english || !"Love".equals(parsed.region.shortcut(3, ""))
        || !"New York".equals(parsed.weatherLocation.city)) {
      throw new AssertionError("Configured LocalStore state mismatch");
    }

    DisplayPreferences dp = DisplayPreferences.fromDisplay(parsed.rawDisplay);
    if (dp.startMinute != 1380 || dp.endMinute != 450 || !"America/New_York".equals(dp.timezone)) {
      throw new AssertionError("Sleep prefs mismatch");
    }

    JSONObject staleNotePatch = FrameModels.withNotePatch(initial, new FrameModels.FrameNote("Old rev", null, null));
    try {
      store.patch(staleNotePatch);
      throw new AssertionError("Stale revision patch must throw LocalStore.Conflict");
    } catch (LocalStore.Conflict expected) {}

    JSONObject notePatch = FrameModels.withNotePatch(afterSetup,
        new FrameModels.FrameNote("Pick up milk", null, "2030-01-01T10:00:00.000Z"));
    JSONObject afterNote = store.patch(notePatch);

    LocalStore reopened = new LocalStore(new File(root, "local"));
    FrameModels.SettingsData recovered = FrameModels.parseSettings(reopened.settings());
    if (recovered.revision != afterNote.getInt("revision") || recovered.needsSetup
        || recovered.photoIds.size() != 220 || recovered.note == null
        || !"Pick up milk".equals(recovered.note.text)
        || !"New York".equals(recovered.weatherLocation.city)
        || !recovered.region.english) {
      throw new AssertionError("Offline reboot recovery lost state");
    }
    File firstAsset = reopened.asset(recovered.photoIds.get(0));
    File lastAsset = reopened.asset(recovered.photoIds.get(219));
    if (firstAsset == null || !firstAsset.isFile() || lastAsset == null || !lastAsset.isFile()) {
      throw new AssertionError("Persisted slideshow assets missing after reopen");
    }

    JSONObject cleared = reopened.patch(FrameModels.withNotePatch(reopened.settings(), null));
    if (FrameModels.parseSettings(cleared).note != null) {
      throw new AssertionError("Note clear did not persist");
    }
  }

  private static void testLegacyTransitionSafety() throws Exception {
    FrameModels.SettingsData freshLocal = FrameModels.parseSettings(LocalSettingsSchema.defaults());

    FrameModels.SettingsData brandNew = FrameModels.mergeLegacyTransition(
        freshLocal, null, null, null, Collections.<String>emptyList());
    if (!brandNew.needsSetup || brandNew.preserveLegacySleepPrefs || brandNew.legacyPhotoFallback) {
      throw new AssertionError("Brand new install must stay clean");
    }

    String legacyRegion = "{\"language\":\"en\",\"shortcuts\":[\"A\",\"B\",\"C\",\"D\"],\"timezone\":\"Europe/London\",\"latitude\":51.5074,\"longitude\":-0.1278}";
    String legacyDisplay = "{\"sleep\":{\"enabled\":true,\"startMinute\":1320,\"endMinute\":420,\"timezone\":\"Europe/London\"},"
        + "\"screensaver\":{\"enabled\":true,\"idleMinutes\":1,\"clock\":{\"x\":50,\"y\":50,\"scale\":1.3,\"color\":\"light\",\"showDate\":false},"
        + "\"background\":{\"kind\":\"slideshow\",\"assetIds\":[\"00000000-0000-4000-8000-000000000001\",\"00000000-0000-4000-8000-000000000002\"],\"intervalSeconds\":60,\"fit\":\"contain\"}}}";
    FrameModels.WeatherLocation legacyLoc = new FrameModels.WeatherLocation("London, UK", 51.5074, -0.1278, "Europe/London");

    FrameModels.SettingsData noCache = FrameModels.mergeLegacyTransition(
        freshLocal, legacyRegion, legacyDisplay, legacyLoc, Collections.<String>emptyList());
    if (!noCache.needsSetup || !noCache.preserveLegacySleepPrefs || noCache.legacyPhotoFallback
        || !noCache.photoIds.isEmpty() || !noCache.region.english || !"London".equals(noCache.weatherLocation.city)
        || !noCache.centerClock || noCache.showDate) {
      throw new AssertionError("Unmigrated device without cached album must preserve region/sleep and never show false success");
    }

    List<String> partialCache = new ArrayList<>(Collections.singletonList("00000000-0000-4000-8000-000000000002"));
    FrameModels.SettingsData withCache = FrameModels.mergeLegacyTransition(
        freshLocal, legacyRegion, legacyDisplay, legacyLoc, partialCache);
    if (!withCache.needsSetup || !withCache.preserveLegacySleepPrefs || !withCache.legacyPhotoFallback
        || withCache.photoIds.size() != 1
        || !"00000000-0000-4000-8000-000000000002".equals(withCache.photoIds.get(0))) {
      throw new AssertionError("Partial legacy cache must play read-only while keeping needsSetup=true");
    }

    JSONObject configuredRoot = LocalSettingsSchema.defaults()
        .put("revision", 1)
        .put("household", new JSONObject().put("language", "pl"));
    FrameModels.SettingsData configured = FrameModels.mergeLegacyTransition(
        FrameModels.parseSettings(configuredRoot), legacyRegion, legacyDisplay, legacyLoc, partialCache);
    if (configured.needsSetup || configured.preserveLegacySleepPrefs || configured.legacyPhotoFallback
        || configured.region.english) {
      throw new AssertionError("Configured LocalStore must override legacy fallback");
    }
  }

  private static void deleteRecursive(File file) {
    if (file == null || !file.exists()) return;
    File[] children = file.listFiles();
    if (children != null) {
      for (File child : children) deleteRecursive(child);
    }
    file.delete();
  }
}
