package app.smartramka;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;

public final class LocalStoreTest {
  private static final String DRAWING = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR4nGNgAAIAAAUAAXpeqz8AAAAASUVORK5CYII=";
  private static int assertions;

  public static void main(String[] args) throws Exception {
    testPhoneAlbum();
    if (args.length > 0 && args[0].equals("phone")) {
      testOrphanCleanupAndActiveUploadProtection();
      System.out.println(assertions + " phone and cleanup assertions passed");
      return;
    }
    testDefaultsAndDefensiveCopies();
    testRestoreRevision();
    testCasPatchConcurrencyAndFullDataPreservation();
    testValidationRejectionsAndSafeIds();
    testOrphanCleanupAndActiveUploadProtection();
    testFlexibleCapacityAndDiskReserve();
    testOver200PhotosAndBackupRoundtrip();
    testPastPreviousCountThresholds();
    testFailedImportsPreserveOldState();
    testTinyZipEntriesBoundedByDiskAndMetadata();
    testCrashRecoveryOnStartup();
    testProgressiveJpegAndManifestOrderAndFrameRegionCompat();
    System.out.println(assertions + " LocalStore assertions passed");
  }

  private static JSONObject phonePatch(JSONObject input) throws Exception {
    File script = new File("../phone/tests/album-patch.ts");
    if (!script.exists()) script = new File("phone/tests/album-patch.ts");
    Process process = new ProcessBuilder("node", script.getAbsolutePath())
        .redirectError(ProcessBuilder.Redirect.INHERIT).start();
    try (java.io.OutputStream stdin = process.getOutputStream()) {
      stdin.write(input.toString().getBytes(StandardCharsets.UTF_8));
    }
    String patch = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    check(process.waitFor() == 0, "phone patch generation failed");
    return new JSONObject(patch);
  }

  private static void testPhoneAlbum() throws Exception {
    File dir = tempDir("phone-album-");
    try {
      LocalStore seed = new LocalStore(new File(dir, "seed"));
      byte[] left = tinyValidJpeg(600, 900, "left");
      byte[] right = tinyValidJpeg(600, 900, "right");
      String a = seed.upload(left), b = seed.upload(right);
      String pair = seed.upload(tinyValidJpeg(1280, 800, "pair"));
      JSONObject display = seed.settings().getJSONObject("display");
      JSONObject bg = new JSONObject().put("kind", "slideshow").put("assetIds", new JSONArray().put(pair))
          .put("fit", "contain").put("intervalSeconds", 60)
          .put("transition", new JSONObject().put("kind", "fade").put("durationMs", 700));
      display.getJSONObject("screensaver").put("background", bg);
      JSONObject slide = new JSONObject().put("assetId", pair).put("sources", new JSONArray().put(1).put(0))
          .put("fit", "contain").put("background", "black");
      JSONObject editor = new JSONObject().put("renderVersion", 2)
          .put("sourceAssetIds", new JSONArray().put(a).put(b)).put("slides", new JSONArray().put(slide));
      seed.patch(new JSONObject().put("expectedRevision", 0).put("display", display).put("slideshowEditor", editor));
      ByteArrayOutputStream backup = new ByteArrayOutputStream();
      seed.exportBackup(backup);
      File root = new File(dir, "live");
      LocalStore live = new LocalStore(root);
      live.importBackup(new ByteArrayInputStream(backup.toByteArray()));
      JSONObject imported = live.settings();
      byte[] third = tinyValidJpeg(800, 600, "third");
      String c = live.upload(third), rendered = live.upload(tinyValidJpeg(1280, 800, "new"));
      JSONObject patch = phonePatch(new JSONObject().put("settings", imported).put("source", c).put("slide", rendered));
      try {
        live.patch(new JSONObject(patch.toString()).put("slideshowEditor", JSONObject.NULL));
        throw new AssertionError("destructive legacy patch accepted");
      } catch (LocalStore.ValidationException expected) {
        check(expected.code.equals("slideshow_editor_required"));
      }
      check(live.settings().similar(imported));
      JSONObject saved = live.patch(patch);
      try {
        live.patch(patch);
        throw new AssertionError("stale phone patch accepted");
      } catch (LocalStore.Conflict expected) {
        check(live.settings().similar(saved));
      }
      live = new LocalStore(root);
      backup.reset();
      live.exportBackup(backup);
      Map<String, byte[]> files = readZipEntries(backup.toByteArray());
      JSONObject exported = new JSONObject(new String(files.get("settings.json"), StandardCharsets.UTF_8));
      JSONObject result = exported.getJSONObject("slideshowEditor");
      check(result.getJSONArray("slides").getJSONObject(0).similar(slide), "paired slide metadata");
      check(result.getInt("renderVersion") == 2);
      check(result.getJSONArray("sourceAssetIds").similar(new JSONArray().put(a).put(b).put(c)));
      check(result.getJSONArray("slides").getJSONObject(1).getJSONArray("sources").getInt(0) == 2);
      bg.getJSONArray("assetIds").put(rendered);
      check(exported.getJSONObject("display").getJSONObject("screensaver").getJSONObject("background").similar(bg));
      check(sha256LowerHex(files.get("assets/" + a + ".jpg")).equals(sha256LowerHex(left)));
      check(sha256LowerHex(files.get("assets/" + b + ".jpg")).equals(sha256LowerHex(right)));
      check(sha256LowerHex(files.get("assets/" + c + ".jpg")).equals(sha256LowerHex(third)));
      live.patch(phonePatch(new JSONObject().put("settings", live.settings()).put("remove", true)));
      check(live.asset(a) == null && live.asset(b) == null && live.asset(c) != null);
      check(live.settings().getJSONObject("slideshowEditor").getJSONArray("slides")
          .getJSONObject(0).getJSONArray("sources").getInt(0) == 0);
      System.out.println("Phone album import, save, reload, export and removal passed");
    } finally {
      deleteTree(dir);
    }
  }

  private static void check(boolean condition, String message) {
    assertions++;
    if (!condition) throw new AssertionError(message);
  }

  private static void check(boolean condition) {
    check(condition, "Assertion failed");
  }

  private static byte[] tinyValidJpeg(int width, int height, String tag) {
    byte[] comment = tag.getBytes(StandardCharsets.UTF_8);
    int comLen = 2 + comment.length;
    ByteArrayOutputStream out = new ByteArrayOutputStream(32 + comment.length);
    out.write(0xFF); out.write(0xD8);
    out.write(0xFF); out.write(0xFE);
    out.write((comLen >>> 8) & 0xFF); out.write(comLen & 0xFF);
    out.write(comment, 0, comment.length);
    out.write(0xFF); out.write(0xC0);
    out.write(0x00); out.write(0x0B);
    out.write(0x08);
    out.write((height >>> 8) & 0xFF); out.write(height & 0xFF);
    out.write((width >>> 8) & 0xFF); out.write(width & 0xFF);
    out.write(0x01); out.write(0x01); out.write(0x11); out.write(0x00);
    out.write(0xFF); out.write(0xD9);
    return out.toByteArray();
  }

  private static byte[] paddedValidJpeg(int totalBytes) {
    byte[] base = tinyValidJpeg(1280, 800, "pad");
    if (totalBytes <= base.length) return base;
    int extra = totalBytes - base.length;
    byte[] out = new byte[totalBytes];
    System.arraycopy(base, 0, out, 0, base.length - 2);
    // Insert valid APP1 padding chunks before EOI
    int pos = base.length - 2;
    int remaining = extra;
    while (remaining > 0) {
      if (remaining < 4) {
        // Fill bytes 0xFF before EOI are valid JPEG padding
        for (int i = 0; i < remaining; i++) out[pos++] = (byte) 0xFF;
        remaining = 0;
      } else {
        int segTotal = Math.min(remaining, 60000);
        int segLen = segTotal - 2;
        out[pos++] = (byte) 0xFF;
        out[pos++] = (byte) 0xE1;
        out[pos++] = (byte) ((segLen >>> 8) & 0xFF);
        out[pos++] = (byte) (segLen & 0xFF);
        pos += segLen - 2;
        remaining -= segTotal;
      }
    }
    out[pos++] = (byte) 0xFF;
    out[pos] = (byte) 0xD9;
    return out;
  }

  private static byte[] readAllBytes(File file) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream((int) file.length());
    byte[] buf = new byte[8192];
    try (FileInputStream in = new FileInputStream(file)) {
      int n;
      while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
    }
    return out.toByteArray();
  }

  private static File tempDir(String prefix) throws IOException {
    return Files.createTempDirectory(prefix).toFile();
  }

  private static void deleteTree(File f) {
    if (f == null || !f.exists()) return;
    if (f.isDirectory()) {
      File[] children = f.listFiles();
      if (children != null) {
        for (File c : children) deleteTree(c);
      }
    }
    f.delete();
  }

  private static void testRestoreRevision() throws Exception {
    File dir = tempDir("restore-revision-");
    try {
      LocalStore source = new LocalStore(new File(dir, "source"));
      JSONObject display = source.settings().getJSONObject("display");
      display.getJSONObject("screensaver").put("note", new JSONObject()
          .put("text", "Restored note").put("expiresAt", JSONObject.NULL));
      source.patch(new JSONObject().put("expectedRevision", 0).put("display", display));
      ByteArrayOutputStream zip = new ByteArrayOutputStream();
      source.exportBackup(zip);
      File root = new File(dir, "live");
      LocalStore live = new LocalStore(root);
      live.patch(new JSONObject().put("expectedRevision", 0));
      for (int revision : new int[] {1, 3}) {
        JSONObject stale = live.settings().getJSONObject("display");
        stale.getJSONObject("screensaver").put("clock", new JSONObject()
            .put("x", 50).put("y", 50).put("scale", 1.4).put("color", "dark").put("showDate", false));
        live.importBackup(new ByteArrayInputStream(zip.toByteArray()));
        try {
          live.patch(new JSONObject().put("expectedRevision", revision).put("display", stale));
          throw new AssertionError("Pre-restore clock edit accepted");
        } catch (LocalStore.Conflict conflict) {
          check(conflict.currentRevision == revision + 1);
        }
        live = new LocalStore(root);
        JSONObject restored = live.settings();
        check(restored.getInt("revision") == revision + 1);
        check("Restored note".equals(restored.getJSONObject("display").getJSONObject("screensaver")
            .getJSONObject("note").getString("text")));
        JSONObject fresh = restored.getJSONObject("display");
        fresh.getJSONObject("screensaver").put("note", JSONObject.NULL);
        check(live.patch(new JSONObject().put("expectedRevision", revision + 1).put("display", fresh))
            .getInt("revision") == revision + 2);
      }
      ByteArrayOutputStream newest = new ByteArrayOutputStream();
      LocalBackupArchive.writeZip(source.settings().put("revision", Integer.MAX_VALUE), dir, newest);
      live.importBackup(new ByteArrayInputStream(newest.toByteArray()));
      check(live.settings().getInt("revision") == Integer.MAX_VALUE);
      try {
        live.importBackup(new ByteArrayInputStream(zip.toByteArray()));
        throw new AssertionError("Restore wrapped revision");
      } catch (LocalStore.BackupException expected) {
        check("revision_overflow".equals(expected.code));
      }
      check(new LocalStore(root).settings().getInt("revision") == Integer.MAX_VALUE);
    } finally {
      deleteTree(dir);
    }
  }

  private static void testDefaultsAndDefensiveCopies() throws Exception {
    File dir = tempDir("local-store-defaults-");
    File restoreDir = tempDir("local-store-defaults-restore-");
    try {
      LocalStore store = new LocalStore(new File(dir, "local"));
      JSONObject initial = store.settings();
      check(initial.getInt("schemaVersion") == 2, "schemaVersion");
      check(initial.getInt("revision") == 0, "initial revision 0");
      check("Warsaw".equals(initial.getJSONObject("weatherLocation").getString("label")));
      check("Europe/Warsaw".equals(initial.getJSONObject("weatherLocation").getString("timezone")));
      check(!initial.has("household"), "household omitted initially");
      check(!initial.has("members"), "members omitted initially");
      check(initial.isNull("slideshowEditor"), "slideshowEditor null initially");
      check(initial.getJSONObject("nativeDisplay").isNull("appliedRevision"));
      check(initial.isNull("sessionExpiresAt"));

      JSONObject display = initial.getJSONObject("display");
      check(display.getJSONObject("sleep").getInt("startMinute") == 1320);
      check(display.getJSONObject("sleep").getInt("endMinute") == 420);
      check("dark".equals(display.getJSONObject("screensaver").getJSONObject("background").getString("palette")));
      check(display.getJSONObject("screensaver").getJSONObject("clock").getInt("x") == 18);

      // Mutating returned object must not affect store
      initial.put("revision", 999);
      initial.getJSONObject("weatherLocation").put("label", "Mutated");
      check(store.settings().getInt("revision") == 0, "defensive copy revision");
      check("Warsaw".equals(store.settings().getJSONObject("weatherLocation").getString("label")), "defensive copy nested");

      // Empty/default backup roundtrip
      ByteArrayOutputStream zipOut = new ByteArrayOutputStream();
      store.exportBackup(zipOut);
      LocalStore restored = new LocalStore(new File(restoreDir, "local"));
      restored.importBackup(new ByteArrayInputStream(zipOut.toByteArray()));
      check(restored.settings().getInt("revision") == 1);
      check("Warsaw".equals(restored.settings().getJSONObject("weatherLocation").getString("label")));
    } finally {
      deleteTree(dir);
      deleteTree(restoreDir);
    }
  }

  private static void testCasPatchConcurrencyAndFullDataPreservation() throws Exception {
    File dir = tempDir("local-store-cas-");
    try {
      File root = new File(dir, "local");
      LocalStore store = new LocalStore(root);
      JSONObject initial = store.settings();

      JSONObject display = new JSONObject(initial.getJSONObject("display").toString());
      JSONObject note = new JSONObject()
          .put("text", "Remember lunch")
          .put("drawing", DRAWING)
          .put("expiresAt", "2030-06-15T18:30:00+02:00");
      display.getJSONObject("screensaver")
          .put("winterTheme", "on")
          .put("note", note)
          .put("clock", new JSONObject().put("x", 50).put("y", 50).put("scale", 1.4).put("color", "dark").put("showDate", false));

      JSONObject patch1 = new JSONObject()
          .put("expectedRevision", 0)
          .put("weatherLocation", new JSONObject()
              .put("label", "  New York  ")
              .put("latitude", 40.7128)
              .put("longitude", -74.006)
              .put("timezone", "America/New_York"))
          .put("members", new JSONArray().put(" Alex ").put("Sam"))
          .put("household", new JSONObject()
              .put("language", "en")
              .put("shortcuts", new JSONArray().put("Lunch").put("Laundry").put("Dishes").put("Hello!")))
          .put("display", display);

      JSONObject after1 = store.patch(patch1);
      check(after1.getInt("revision") == 1, "revision incremented to 1");
      check("New York".equals(after1.getJSONObject("weatherLocation").getString("label")), "trimmed label");
      check("America/New_York".equals(after1.getJSONObject("display").getJSONObject("sleep").getString("timezone")),
          "sleep timezone synced to weatherLocation when household set");
      check("Alex".equals(after1.getJSONArray("members").getString(0)), "trimmed member");
      check("Hello!".equals(after1.getJSONObject("household").getJSONArray("shortcuts").getString(3)), "shortcuts saved");
      check("Remember lunch".equals(after1.getJSONObject("display").getJSONObject("screensaver").getJSONObject("note").getString("text")));

      // Display-only patch with old sleep timezone must keep synced timezone and preserve household/members/shortcuts
      JSONObject displayWithOldTz = new JSONObject(after1.getJSONObject("display").toString());
      displayWithOldTz.getJSONObject("sleep").put("timezone", "Europe/Warsaw");
      JSONObject after2 = store.patch(new JSONObject().put("expectedRevision", 1).put("display", displayWithOldTz));
      check(after2.getInt("revision") == 2);
      check("America/New_York".equals(after2.getJSONObject("display").getJSONObject("sleep").getString("timezone")),
          "household keeps sleep timezone synced");
      check("en".equals(after2.getJSONObject("household").getString("language")));
      check("Dishes".equals(after2.getJSONObject("household").getJSONArray("shortcuts").getString(2)));
      check(after2.getJSONArray("members").length() == 2);

      // Stale revision throws Conflict without mutating state
      boolean gotConflict = false;
      try {
        store.patch(new JSONObject().put("expectedRevision", 1));
      } catch (LocalStore.Conflict conflict) {
        gotConflict = true;
        check(conflict.expectedRevision == 1 && conflict.currentRevision == 2, "conflict metadata");
      }
      check(gotConflict, "stale revision must throw LocalStore.Conflict");
      check(store.settings().getInt("revision") == 2, "revision unchanged after conflict");

      // Concurrent CAS race: 8 threads try expectedRevision=2 -> exactly 1 wins, 7 Conflict
      ExecutorService pool = Executors.newFixedThreadPool(8);
      try {
        List<Callable<String>> tasks = new ArrayList<Callable<String>>();
        for (int i = 0; i < 8; i++) {
          final String member = "User" + i;
          tasks.add(new Callable<String>() {
            @Override public String call() throws Exception {
              try {
                store.patch(new JSONObject()
                    .put("expectedRevision", 2)
                    .put("members", new JSONArray().put(member)));
                return "ok";
              } catch (LocalStore.Conflict c) {
                return "conflict";
              }
            }
          });
        }
        int wins = 0;
        int conflicts = 0;
        for (Future<String> f : pool.invokeAll(tasks)) {
          String res = f.get();
          if ("ok".equals(res)) wins++;
          else if ("conflict".equals(res)) conflicts++;
        }
        check(wins == 1 && conflicts == 7, "CAS race expected 1 win & 7 conflicts, got " + wins + "/" + conflicts);
        check(store.settings().getInt("revision") == 3);
      } finally {
        pool.shutdownNow();
      }

      // Persistence across reopen
      LocalStore reopened = new LocalStore(root);
      JSONObject persisted = reopened.settings();
      check(persisted.getInt("revision") == 3, "reopened revision");
      check("New York".equals(persisted.getJSONObject("weatherLocation").getString("label")));
      check("Hello!".equals(persisted.getJSONObject("household").getJSONArray("shortcuts").getString(3)));
      check(DRAWING.equals(
          persisted.getJSONObject("display").getJSONObject("screensaver").getJSONObject("note").getString("drawing")));
    } finally {
      deleteTree(dir);
    }
  }

  private static void testValidationRejectionsAndSafeIds() throws Exception {
    File dir = tempDir("local-store-validation-");
    try {
      LocalStore store = new LocalStore(new File(dir, "local"));
      String assetId = store.upload(tinyValidJpeg(1280, 800, "v1"));
      check(store.asset(assetId) != null && store.asset(assetId).isFile());

      // Path traversal and malformed IDs
      String[] badIds = new String[] {
          null, "", "../settings.json", "../../etc/passwd", "/etc/passwd",
          "a/b", "a\\b", assetId.toUpperCase(), "not-a-uuid",
          assetId + "\0.jpg", UUID.randomUUID().toString()
      };
      for (String bad : badIds) {
        check(store.asset(bad) == null, "bad or missing asset ID must return null: " + bad);
      }

      // Invalid JPEG uploads
      byte[] badDims = tinyValidJpeg(2816, 800, "wide");
      byte[] badPixels = tinyValidJpeg(2000, 2000, "pixels");
      byte[] tooBig = new byte[LocalJpeg.MAX_ASSET_BYTES + 1];
      tooBig[0] = (byte) 0xFF; tooBig[1] = (byte) 0xD8;
      tooBig[tooBig.length - 2] = (byte) 0xFF; tooBig[tooBig.length - 1] = (byte) 0xD9;

      for (byte[] badJpeg : new byte[][] { null, new byte[0], new byte[] { 1, 2, 3 }, badDims, badPixels, tooBig }) {
        boolean rejected = false;
        try {
          store.upload(badJpeg);
        } catch (LocalStore.ValidationException e) {
          rejected = true;
        }
        check(rejected, "invalid JPEG should be rejected");
      }

      // Invalid patches
      String missingUuid = UUID.randomUUID().toString();
      JSONObject baseDisplay = store.settings().getJSONObject("display");
      JSONObject badSleep = new JSONObject(baseDisplay.toString());
      badSleep.getJSONObject("sleep").put("endMinute", 1320);

      JSONObject badNote = new JSONObject(baseDisplay.toString());
      badNote.getJSONObject("screensaver").put("note", new JSONObject().put("text", "   ").put("expiresAt", JSONObject.NULL));

      JSONObject missingAssetDisplay = new JSONObject(baseDisplay.toString());
      missingAssetDisplay.getJSONObject("screensaver").put("background",
          new JSONObject().put("kind", "image").put("assetId", missingUuid));

      JSONObject mismatchDisplay = new JSONObject(baseDisplay.toString());
      mismatchDisplay.getJSONObject("screensaver").put("background",
          new JSONObject().put("kind", "slideshow")
              .put("assetIds", new JSONArray().put(assetId))
              .put("intervalSeconds", 30)
              .put("fit", "cover"));
      JSONObject mismatchEditor = new JSONObject()
          .put("sourceAssetIds", new JSONArray().put(assetId))
          .put("slides", new JSONArray());

      JSONObject[] invalidPatches = new JSONObject[] {
          new JSONObject().put("expectedRevision", 0).put("unknownKey", true),
          new JSONObject().put("expectedRevision", -1),
          new JSONObject().put("display", baseDisplay),
          new JSONObject().put("expectedRevision", 0).put("household",
              new JSONObject().put("language", "en").put("shortcuts", new JSONArray().put("OnlyOne"))),
          new JSONObject().put("expectedRevision", 0).put("household",
              new JSONObject().put("language", "en").put("shortcuts", new JSONArray().put("A").put("").put("C").put("D"))),
          new JSONObject().put("expectedRevision", 0).put("members", new JSONArray().put("__proto__")),
          new JSONObject().put("expectedRevision", 0).put("weatherLocation",
              new JSONObject().put("label", "X").put("latitude", 0).put("longitude", 0).put("timezone", "Invalid/City")),
          new JSONObject().put("expectedRevision", 0).put("display", badSleep),
          new JSONObject().put("expectedRevision", 0).put("display", badNote),
          new JSONObject().put("expectedRevision", 0).put("display", missingAssetDisplay),
          new JSONObject().put("expectedRevision", 0).put("display", mismatchDisplay).put("slideshowEditor", mismatchEditor),
      };
      for (JSONObject badPatch : invalidPatches) {
        boolean rejected = false;
        try {
          store.patch(badPatch);
        } catch (LocalStore.ValidationException e) {
          rejected = true;
        }
        check(rejected, "invalid patch must fail validation: " + badPatch);
      }
      check(store.settings().getInt("revision") == 0, "revision unchanged after invalid patches");
    } finally {
      deleteTree(dir);
    }
  }

  private static void testOrphanCleanupAndActiveUploadProtection() throws Exception {
    File dir = tempDir("local-store-orphans-");
    try {
      final long[] now = new long[] { 1_700_000_000_000L };
      LocalStore.Clock fakeClock = new LocalStore.Clock() {
        @Override public long nowMs() { return now[0]; }
      };
      LocalStore.DiskSpace bigDisk = new LocalStore.DiskSpace() {
        @Override public long usableBytes(File d) { return 2L * 1024 * 1024 * 1024; }
        @Override public long totalBytes(File d) { return 8L * 1024 * 1024 * 1024; }
      };
      LocalStore store = new LocalStore(new File(dir, "local"), fakeClock, bigDisk, LocalStore.DEFAULT_RESERVE_BYTES);

      String src1 = store.upload(tinyValidJpeg(1000, 800, "src1"));
      String src2 = store.upload(tinyValidJpeg(1000, 800, "src2"));
      String slide1 = store.upload(tinyValidJpeg(1280, 800, "slide1"));
      String slide2 = store.upload(tinyValidJpeg(1280, 800, "slide2"));

      JSONObject display = store.settings().getJSONObject("display");
      display.getJSONObject("screensaver").put("background", new JSONObject()
          .put("kind", "slideshow")
          .put("assetIds", new JSONArray().put(slide1).put(slide2))
          .put("intervalSeconds", 60)
          .put("fit", "cover"));
      JSONObject editor = new JSONObject()
          .put("renderVersion", 2)
          .put("sourceAssetIds", new JSONArray().put(src1).put(src2))
          .put("slides", new JSONArray()
              .put(new JSONObject().put("sources", new JSONArray().put(0)).put("assetId", slide1).put("fit", "cover").put("background", "blur"))
              .put(new JSONObject().put("sources", new JSONArray().put(1)).put("assetId", slide2).put("fit", "contain").put("background", "black")));

      store.patch(new JSONObject().put("expectedRevision", 0).put("display", display).put("slideshowEditor", editor));

      // Switch to palette while keeping slideshowEditor: all 4 assets must remain!
      JSONObject paletteDisplay = store.settings().getJSONObject("display");
      paletteDisplay.getJSONObject("screensaver").put("background", new JSONObject().put("kind", "palette").put("palette", "dark"));
      store.patch(new JSONObject().put("expectedRevision", 1).put("display", paletteDisplay));
      check(store.asset(src1) != null && store.asset(src2) != null && store.asset(slide1) != null && store.asset(slide2) != null,
          "editor sources and slides retained during palette mode");

      // Cannot deleteStaged a retained asset
      check(!store.deleteStaged(src1), "cannot delete retained source via deleteStaged");
      check(store.asset(src1) != null);

      // Advance clock 2 hours: retained assets MUST survive TTL pruning
      now[0] += 2 * LocalStore.STAGED_ASSET_TTL_MS;
      String freshStaged = store.upload(tinyValidJpeg(640, 480, "fresh-staged"));
      check(store.asset(src1) != null && store.asset(slide2) != null, "retained assets never expire");

      // Unrelated note patch immediately after upload must NOT delete fresh staged upload
      JSONObject withNote = store.settings().getJSONObject("display");
      withNote.getJSONObject("screensaver").put("note", new JSONObject().put("text", "Hi").put("expiresAt", JSONObject.NULL));
      store.patch(new JSONObject().put("expectedRevision", 2).put("display", withNote));
      check(store.asset(freshStaged) != null, "in-progress/recent staged upload must survive unrelated patch");

      // Advance clock past TTL -> expired staged asset IS pruned on next patch
      now[0] += LocalStore.STAGED_ASSET_TTL_MS + 1;
      store.patch(new JSONObject().put("expectedRevision", 3));
      check(store.asset(freshStaged) == null, "expired staged asset pruned");
      check(store.asset(src1) != null && store.asset(slide1) != null, "retained assets still intact");

      // Explicitly remove the whole album.
      store.patch(new JSONObject().put("expectedRevision", 4).put("slideshowEditor", new JSONObject()
          .put("sourceAssetIds", new JSONArray()).put("slides", new JSONArray())));
      check(store.asset(src1) == null && store.asset(src2) == null
          && store.asset(slide1) == null && store.asset(slide2) == null,
          "removed retained assets deleted on patch");
    } finally {
      deleteTree(dir);
    }
  }

  private static void testFlexibleCapacityAndDiskReserve() throws Exception {
    File dir = tempDir("local-store-capacity-");
    try {
      final long reserve = 64L * 1024 * 1024;
      final long[] now = new long[] { 1_700_000_000_000L };
      final File root = new File(dir, "local");
      final long baseUsable = reserve + 2L * 1024 * 1024; // 2 MiB above reserve

      LocalStore.Clock fakeClock = new LocalStore.Clock() {
        @Override public long nowMs() { return now[0]; }
      };
      LocalStore.DiskSpace simulatedDisk = new LocalStore.DiskSpace() {
        @Override public long usableBytes(File d) {
          return Math.max(0L, baseUsable - directoryBytes(root));
        }
        @Override public long totalBytes(File d) { return 4L * 1024 * 1024 * 1024; }
      };

      LocalStore store = new LocalStore(root, fakeClock, simulatedDisk, reserve);
      JSONObject cap0 = store.capacity();
      check(cap0.getLong("reserveBytes") == reserve);
      check(cap0.getLong("availableBytes") == 2L * 1024 * 1024);
      check(cap0.getLong("estimatedAdditionalAssets") == 2L);
      check(!cap0.has("maxTotalAssets"), "capacity must not expose arbitrary maxTotalAssets cap");
      check(cap0.getInt("maxAssetBytes") == LocalJpeg.MAX_ASSET_BYTES);

      // Estimate is worst-case (1 MiB/asset) and must NOT act as an arbitrary count cap:
      // 10 small 50 KiB JPEGs (500 KiB total) fit easily in 2 MiB despite estimatedAdditionalAssets == 2.
      byte[] jpeg50k = paddedValidJpeg(50 * 1024);
      List<String> smallIds = new ArrayList<String>(10);
      for (int i = 0; i < 10; i++) {
        smallIds.add(store.upload(jpeg50k));
      }
      check(store.capacity().getInt("stagedAssets") == 10, "small uploads must exceed estimatedAdditionalAssets");
      for (String smallId : smallIds) {
        check(store.deleteStaged(smallId), "cleanup small staged upload");
      }

      byte[] jpeg900k = paddedValidJpeg(900 * 1024);
      String id1 = store.upload(jpeg900k);
      String id2 = store.upload(jpeg900k);
      JSONObject capAfter2 = store.capacity();
      check(capAfter2.getInt("stagedAssets") == 2);
      check(capAfter2.getInt("retainedAssets") == 0);
      check(capAfter2.getLong("stagedBytes") == 2L * jpeg900k.length);

      // Next 500 KiB upload would breach reserve -> must reject with CapacityException
      boolean rejectedFull = false;
      try {
        store.upload(paddedValidJpeg(500 * 1024));
      } catch (LocalStore.CapacityException e) {
        rejectedFull = "storage_full".equals(e.code);
      }
      check(rejectedFull, "upload breaching reserve must throw CapacityException(storage_full)");

      // Patching settings (without adding space) still works while at reserve boundary
      store.patch(new JSONObject().put("expectedRevision", 0));
      check(store.settings().getInt("revision") == 1);

      // Expire the two staged uploads -> next upload automatically prunes them and succeeds!
      now[0] += LocalStore.STAGED_ASSET_TTL_MS + 1;
      String id3 = store.upload(paddedValidJpeg(500 * 1024));
      check(store.asset(id1) == null && store.asset(id2) == null, "expired staged pruned to reclaim space");
      check(store.asset(id3) != null, "upload succeeded after reclaiming expired staged assets");

      // Large disk estimate must not be clamped to the old 10,000 hard cap
      LocalStore.DiskSpace largeDisk = new LocalStore.DiskSpace() {
        @Override public long usableBytes(File d) { return reserve + 20L * 1024 * 1024 * 1024; }
        @Override public long totalBytes(File d) { return 32L * 1024 * 1024 * 1024; }
      };
      LocalStore largeStore = new LocalStore(new File(dir, "large"), fakeClock, largeDisk, reserve);
      JSONObject largeCap = largeStore.capacity();
      check(largeCap.getLong("estimatedAdditionalAssets") == 20_480L,
          "large disk estimate must scale past old 10,000 cap");
      check(!largeCap.has("maxTotalAssets"), "large disk capacity has no maxTotalAssets cap");
    } finally {
      deleteTree(dir);
    }
  }

  private static void testOver200PhotosAndBackupRoundtrip() throws Exception {
    File srcDir = tempDir("local-store-220-src-");
    File dstDir = tempDir("local-store-220-dst-");
    try {
      LocalStore store = new LocalStore(new File(srcDir, "local"));
      int count = 220;
      List<String> sourceIds = new ArrayList<String>(count);
      List<String> slideIds = new ArrayList<String>(count);
      Map<String, byte[]> expectedBytes = new HashMap<String, byte[]>();

      for (int i = 0; i < count; i++) {
        byte[] srcJpeg = tinyValidJpeg(800, 600, "source-" + i);
        String srcId = store.upload(srcJpeg);
        sourceIds.add(srcId);
        expectedBytes.put(srcId, srcJpeg);

        byte[] slideJpeg = tinyValidJpeg(1280, 800, "slide-" + i);
        String slideId = store.upload(slideJpeg);
        slideIds.add(slideId);
        expectedBytes.put(slideId, slideJpeg);
      }

      // Also upload 3 unreferenced staged assets that must NOT end up in the backup
      List<String> extraStaged = new ArrayList<String>();
      for (int i = 0; i < 3; i++) {
        extraStaged.add(store.upload(tinyValidJpeg(320, 240, "staged-" + i)));
      }

      JSONArray bgAssetIds = new JSONArray();
      JSONArray editorSources = new JSONArray();
      JSONArray editorSlides = new JSONArray();
      for (int i = 0; i < count; i++) {
        editorSources.put(sourceIds.get(i));
        bgAssetIds.put(slideIds.get(i));
        JSONArray slideSources = new JSONArray().put(i);
        if (i % 5 == 0) slideSources.put((i + 1) % count);
        if (i % 15 == 0) slideSources.put((i + 2) % count);
        editorSlides.put(new JSONObject()
            .put("sources", slideSources)
            .put("assetId", slideIds.get(i))
            .put("fit", i % 2 == 0 ? "cover" : "contain")
            .put("background", i % 2 == 0 ? "blur" : "black"));
      }

      JSONObject display = store.settings().getJSONObject("display");
      display.getJSONObject("screensaver")
          .put("winterTheme", "on")
          .put("note", new JSONObject()
              .put("text", "220+ photo trip!")
              .put("drawing", DRAWING)
              .put("expiresAt", "2030-05-01T12:00:00.000Z"))
          .put("background", new JSONObject()
              .put("kind", "slideshow")
              .put("assetIds", bgAssetIds)
              .put("intervalSeconds", 30)
              .put("fit", "cover")
              .put("transition", new JSONObject().put("kind", "fade").put("durationMs", 700)));

      JSONObject patched = store.patch(new JSONObject()
          .put("expectedRevision", 0)
          .put("weatherLocation", new JSONObject()
              .put("label", "Kraków, Poland")
              .put("latitude", 50.0647)
              .put("longitude", 19.9450)
              .put("timezone", "Europe/Warsaw"))
          .put("members", new JSONArray().put("Ala").put("Ola"))
          .put("household", new JSONObject()
              .put("language", "pl")
              .put("shortcuts", new JSONArray().put("Obiad").put("Pranie").put("Zmywarka").put("Buziaki!")))
          .put("display", display)
          .put("slideshowEditor", new JSONObject()
              .put("renderVersion", 2)
              .put("sourceAssetIds", editorSources)
              .put("slides", editorSlides)));

      check(patched.getInt("revision") == 1, "revision 1 after >200 photo patch");
      check(patched.getJSONObject("display").getJSONObject("screensaver")
          .getJSONObject("background").getJSONArray("assetIds").length() == count);
      check(patched.getJSONObject("slideshowEditor").getJSONArray("sourceAssetIds").length() == count);
      check(patched.getJSONObject("slideshowEditor").getJSONArray("slides").length() == count);
      check(store.capacity().getInt("retainedAssets") == count * 2, "440 retained assets");
      check(store.capacity().getInt("stagedAssets") == 3, "3 staged assets");

      // Export backup and inspect ZIP format & manifest
      ByteArrayOutputStream backupOut = new ByteArrayOutputStream();
      store.exportBackup(backupOut);
      byte[] zipBytes = backupOut.toByteArray();

      Map<String, byte[]> zipEntries = readZipEntries(zipBytes);
      check(zipEntries.containsKey("manifest.json"), "manifest.json in zip");
      check(zipEntries.containsKey("settings.json"), "settings.json in zip");
      check(zipEntries.size() == 2 + count * 2, "zip contains manifest + settings + 440 assets (no staged)");
      JSONObject manifest = new JSONObject(new String(zipEntries.get("manifest.json"), StandardCharsets.UTF_8));
      check(manifest.getInt("version") == 1, "manifest version 1");
      JSONObject manifestFiles = manifest.getJSONObject("files");
      check(manifestFiles.length() == 1 + count * 2, "manifest files count");
      check(sha256LowerHex(zipEntries.get("settings.json")).equals(manifestFiles.getString("settings.json")),
          "settings.json sha256 matches");

      // Import into brand-new store
      File dstRoot = new File(dstDir, "local");
      LocalStore restored = new LocalStore(dstRoot);
      restored.importBackup(new ByteArrayInputStream(zipBytes));

      JSONObject restoredSettings = restored.settings();
      check(restoredSettings.getInt("revision") == 1, "restored revision");
      check("Kraków, Poland".equals(restoredSettings.getJSONObject("weatherLocation").getString("label")));
      check("Buziaki!".equals(restoredSettings.getJSONObject("household").getJSONArray("shortcuts").getString(3)));
      check("220+ photo trip!".equals(
          restoredSettings.getJSONObject("display").getJSONObject("screensaver").getJSONObject("note").getString("text")));
      check(restoredSettings.getJSONObject("slideshowEditor").getJSONArray("sourceAssetIds").length() == count);
      check(restoredSettings.getJSONObject("slideshowEditor").getJSONArray("slides").length() == count);

      for (Map.Entry<String, byte[]> entry : expectedBytes.entrySet()) {
        File f = restored.asset(entry.getKey());
        check(f != null && f.isFile(), "restored asset exists: " + entry.getKey());
        check(Arrays.equals(entry.getValue(), readAllBytes(f)), "restored asset bytes match: " + entry.getKey());
      }
      for (String stagedId : extraStaged) {
        check(restored.asset(stagedId) == null, "unreferenced staged asset not in backup");
      }

      // Reopen restored store and verify persistence
      LocalStore reopened = new LocalStore(dstRoot);
      check(reopened.settings().getInt("revision") == 1);
      check(reopened.asset(slideIds.get(count - 1)) != null);
      check(reopened.asset(sourceIds.get(count - 1)) != null);
    } finally {
      deleteTree(srcDir);
      deleteTree(dstDir);
    }
  }

  private static void testPastPreviousCountThresholds() throws Exception {
    File srcDir = tempDir("local-store-past-caps-src-");
    File dstDir = tempDir("local-store-past-caps-dst-");
    File backupFile = new File(srcDir, "large-backup.zip");
    try {
      LocalStore.Clock fixedClock = new LocalStore.Clock() {
        @Override public long nowMs() { return 1_700_000_000_000L; }
      };
      LocalStore.DiskSpace spaciousDisk = new LocalStore.DiskSpace() {
        @Override public long usableBytes(File d) { return 4L * 1024 * 1024 * 1024; }
        @Override public long totalBytes(File d) { return 8L * 1024 * 1024 * 1024; }
      };
      LocalStore store = new LocalStore(
          new File(srcDir, "local"), fixedClock, spaciousDisk, LocalStore.DEFAULT_RESERVE_BYTES);

      // Exceed old caps: >4,000 staged, >5,000 sources, >5,000 slides, >10,000 total assets.
      int slideCount = 5200;
      byte[] srcJpeg = tinyValidJpeg(640, 480, "s");
      byte[] slideJpeg = tinyValidJpeg(1280, 800, "p");

      List<String> sourceIds = new ArrayList<String>(slideCount);
      List<String> slideIds = new ArrayList<String>(slideCount);
      for (int i = 0; i < slideCount; i++) {
        sourceIds.add(store.upload(srcJpeg));
      }
      // At this point 5,200 assets are staged simultaneously (> old 4,000 staged cap).
      check(store.capacity().getInt("stagedAssets") == slideCount, "5,200 staged assets allowed");
      for (int i = 0; i < slideCount; i++) {
        slideIds.add(store.upload(slideJpeg));
      }
      // 10,400 assets staged simultaneously (> old 10,000 total asset cap).
      check(store.capacity().getInt("totalAssets") == slideCount * 2, "10,400 total staged assets allowed");

      JSONArray bgIds = new JSONArray();
      JSONArray editorSources = new JSONArray();
      JSONArray editorSlides = new JSONArray();
      for (int i = 0; i < slideCount; i++) {
        editorSources.put(sourceIds.get(i));
        bgIds.put(slideIds.get(i));
        editorSlides.put(new JSONObject()
            .put("sources", new JSONArray().put(i))
            .put("assetId", slideIds.get(i))
            .put("fit", "cover")
            .put("background", "blur"));
      }

      JSONObject display = store.settings().getJSONObject("display");
      display.getJSONObject("screensaver").put("background", new JSONObject()
          .put("kind", "slideshow")
          .put("assetIds", bgIds)
          .put("intervalSeconds", 30)
          .put("fit", "cover"));
      JSONObject patched = store.patch(new JSONObject()
          .put("expectedRevision", 0)
          .put("display", display)
          .put("slideshowEditor", new JSONObject()
              .put("renderVersion", 2)
              .put("sourceAssetIds", editorSources)
              .put("slides", editorSlides)));

      check(patched.getInt("revision") == 1, "patch past 5,000 sources/slides succeeded");
      JSONObject capAfterPatch = store.capacity();
      check(capAfterPatch.getInt("retainedAssets") == slideCount * 2, "10,400 retained assets");
      check(capAfterPatch.getInt("stagedAssets") == 0, "0 staged assets after patch");

      // Stream backup export to file and restore into fresh store (past old 10,000 restore cap)
      try (FileOutputStream fos = new FileOutputStream(backupFile)) {
        store.exportBackup(fos);
      }

      LocalStore restored = new LocalStore(
          new File(dstDir, "local"), fixedClock, spaciousDisk, LocalStore.DEFAULT_RESERVE_BYTES);
      try (FileInputStream fis = new FileInputStream(backupFile)) {
        restored.importBackup(fis);
      }

      JSONObject restoredSettings = restored.settings();
      check(restoredSettings.getInt("revision") == 1, "restored revision 1");
      check(restoredSettings.getJSONObject("display").getJSONObject("screensaver")
          .getJSONObject("background").getJSONArray("assetIds").length() == slideCount,
          "restored 5,200 slides");
      check(restoredSettings.getJSONObject("slideshowEditor").getJSONArray("sourceAssetIds").length() == slideCount,
          "restored 5,200 sources");
      check(restored.capacity().getInt("retainedAssets") == slideCount * 2, "restored 10,400 assets");
      check(Arrays.equals(srcJpeg, readAllBytes(restored.asset(sourceIds.get(0)))), "first source matches");
      check(Arrays.equals(slideJpeg, readAllBytes(restored.asset(slideIds.get(slideCount - 1)))), "last slide matches");
    } finally {
      deleteTree(srcDir);
      deleteTree(dstDir);
    }
  }

  private static void testFailedImportsPreserveOldState() throws Exception {
    File liveDir = tempDir("local-store-live-");
    File altDir = tempDir("local-store-alt-");
    try {
      File liveRoot = new File(liveDir, "local");
      LocalStore live = new LocalStore(liveRoot);
      byte[] liveSrcBytes = tinyValidJpeg(640, 480, "live-source");
      byte[] liveSlideBytes = tinyValidJpeg(1280, 800, "live-slide");
      String liveSrc = live.upload(liveSrcBytes);
      String liveSlide = live.upload(liveSlideBytes);

      JSONObject liveDisplay = live.settings().getJSONObject("display");
      liveDisplay.getJSONObject("screensaver")
          .put("note", new JSONObject().put("text", "Keep me safe").put("expiresAt", JSONObject.NULL))
          .put("background", new JSONObject()
              .put("kind", "slideshow")
              .put("assetIds", new JSONArray().put(liveSlide))
              .put("intervalSeconds", 120)
              .put("fit", "contain"));
      live.patch(new JSONObject()
          .put("expectedRevision", 0)
          .put("household", new JSONObject()
              .put("language", "en")
              .put("shortcuts", new JSONArray().put("A").put("B").put("C").put("D")))
          .put("display", liveDisplay)
          .put("slideshowEditor", new JSONObject()
              .put("sourceAssetIds", new JSONArray().put(liveSrc))
              .put("slides", new JSONArray().put(new JSONObject()
                  .put("sources", new JSONArray().put(0))
                  .put("assetId", liveSlide)
                  .put("fit", "contain")
                  .put("background", "black")))));
      live.patch(new JSONObject().put("expectedRevision", 1)); // revision 2
      String liveSnapshotJson = live.settings().toString();

      // Build a valid alternate backup to tamper with in each test case
      LocalStore alt = new LocalStore(new File(altDir, "local"));
      byte[] altBytes = tinyValidJpeg(1280, 800, "alt-photo");
      String altId = alt.upload(altBytes);
      JSONObject altDisplay = alt.settings().getJSONObject("display");
      altDisplay.getJSONObject("screensaver").put("background", new JSONObject().put("kind", "image").put("assetId", altId));
      alt.patch(new JSONObject().put("expectedRevision", 0).put("display", altDisplay));
      ByteArrayOutputStream altZipOut = new ByteArrayOutputStream();
      alt.exportBackup(altZipOut);
      byte[] validAltZip = altZipOut.toByteArray();
      Map<String, byte[]> altEntries = readZipEntries(validAltZip);

      // Build list of hostile / corrupted backups
      List<byte[]> badBackups = new ArrayList<byte[]>();

      // 1. Not a zip
      badBackups.add("this is not a zip".getBytes(StandardCharsets.UTF_8));
      // 2. Truncated zip
      badBackups.add(Arrays.copyOf(validAltZip, validAltZip.length / 2));
      // 3. Zip-slip: ../evil.txt
      Map<String, byte[]> zipSlip1 = new HashMap<String, byte[]>(altEntries);
      zipSlip1.put("../evil.txt", "pwn".getBytes(StandardCharsets.UTF_8));
      badBackups.add(buildZip(zipSlip1));
      // 4. Zip-slip: assets/../../evil.jpg
      Map<String, byte[]> zipSlip2 = new HashMap<String, byte[]>(altEntries);
      zipSlip2.put("assets/../../evil.jpg", altBytes);
      badBackups.add(buildZip(zipSlip2));
      // 5. Absolute path
      Map<String, byte[]> zipSlip3 = new HashMap<String, byte[]>(altEntries);
      zipSlip3.put("/etc/passwd", "x".getBytes(StandardCharsets.UTF_8));
      badBackups.add(buildZip(zipSlip3));
      // 6. Missing manifest.json
      Map<String, byte[]> noManifest = new HashMap<String, byte[]>(altEntries);
      noManifest.remove("manifest.json");
      badBackups.add(buildZip(noManifest));
      // 7. Missing settings.json
      Map<String, byte[]> noSettings = new HashMap<String, byte[]>(altEntries);
      noSettings.remove("settings.json");
      badBackups.add(buildZip(noSettings));
      // 8. Wrong manifest version
      Map<String, byte[]> badVer = new HashMap<String, byte[]>(altEntries);
      JSONObject mBadVer = new JSONObject(new String(altEntries.get("manifest.json"), StandardCharsets.UTF_8));
      mBadVer.put("version", 2);
      badVer.put("manifest.json", mBadVer.toString().getBytes(StandardCharsets.UTF_8));
      badBackups.add(buildZip(badVer));
      // 9. Corrupt hash for settings.json
      Map<String, byte[]> badSettingsHash = new HashMap<String, byte[]>(altEntries);
      JSONObject mBadS = new JSONObject(new String(altEntries.get("manifest.json"), StandardCharsets.UTF_8));
      mBadS.getJSONObject("files").put("settings.json", "0000000000000000000000000000000000000000000000000000000000000000");
      badSettingsHash.put("manifest.json", mBadS.toString().getBytes(StandardCharsets.UTF_8));
      badBackups.add(buildZip(badSettingsHash));
      // 10. Corrupt hash for asset
      Map<String, byte[]> badAssetHash = new HashMap<String, byte[]>(altEntries);
      badAssetHash.put("assets/" + altId + ".jpg", tinyValidJpeg(1280, 800, "tampered-photo"));
      badBackups.add(buildZip(badAssetHash));
      // 11. Missing asset declared in manifest
      Map<String, byte[]> missingAsset = new HashMap<String, byte[]>(altEntries);
      missingAsset.remove("assets/" + altId + ".jpg");
      badBackups.add(buildZip(missingAsset));
      // 12. Extra undeclared file in zip
      Map<String, byte[]> extraFile = new HashMap<String, byte[]>(altEntries);
      extraFile.put("assets/" + UUID.randomUUID().toString() + ".jpg", tinyValidJpeg(320, 240, "extra"));
      badBackups.add(buildZip(extraFile));
      // 13. Valid manifest, but settings.json references missing asset
      Map<String, byte[]> danglingRef = new HashMap<String, byte[]>();
      danglingRef.put("settings.json", altEntries.get("settings.json"));
      danglingRef.put("manifest.json", new JSONObject()
          .put("version", 1)
          .put("files", new JSONObject().put("settings.json", sha256LowerHex(altEntries.get("settings.json"))))
          .toString().getBytes(StandardCharsets.UTF_8));
      badBackups.add(buildZip(danglingRef));
      // 14. Valid manifest + matching sha256, but asset bytes are NOT a valid JPEG
      Map<String, byte[]> fakeJpeg = new HashMap<String, byte[]>();
      byte[] notJpeg = "NOT A REAL JPEG FILE AT ALL".getBytes(StandardCharsets.UTF_8);
      fakeJpeg.put("settings.json", altEntries.get("settings.json"));
      fakeJpeg.put("assets/" + altId + ".jpg", notJpeg);
      fakeJpeg.put("manifest.json", new JSONObject()
          .put("version", 1)
          .put("files", new JSONObject()
              .put("settings.json", sha256LowerHex(altEntries.get("settings.json")))
              .put("assets/" + altId + ".jpg", sha256LowerHex(notJpeg)))
          .toString().getBytes(StandardCharsets.UTF_8));
      badBackups.add(buildZip(fakeJpeg));
      // 15. Valid manifest + valid JPEG, but asset is NOT referenced by settings.json
      Map<String, byte[]> unreferencedAsset = new HashMap<String, byte[]>();
      String extraId = UUID.randomUUID().toString();
      byte[] extraJpeg = tinyValidJpeg(320, 240, "unreferenced");
      unreferencedAsset.put("settings.json", altEntries.get("settings.json"));
      unreferencedAsset.put("assets/" + altId + ".jpg", altBytes);
      unreferencedAsset.put("assets/" + extraId + ".jpg", extraJpeg);
      unreferencedAsset.put("manifest.json", new JSONObject()
          .put("version", 1)
          .put("files", new JSONObject()
              .put("settings.json", sha256LowerHex(altEntries.get("settings.json")))
              .put("assets/" + altId + ".jpg", sha256LowerHex(altBytes))
              .put("assets/" + extraId + ".jpg", sha256LowerHex(extraJpeg)))
          .toString().getBytes(StandardCharsets.UTF_8));
      badBackups.add(buildZip(unreferencedAsset));

      for (int i = 0; i < badBackups.size(); i++) {
        boolean failed = false;
        try {
          live.importBackup(new ByteArrayInputStream(badBackups.get(i)));
        } catch (IOException expected) {
          failed = true;
          if (i != 1) check(expected instanceof java.util.zip.ZipException, "invalid backup #" + i + " should be ZipException");
        }
        check(failed, "corrupted/invalid backup #" + i + " must fail import");
        check(liveSnapshotJson.equals(live.settings().toString()), "old settings preserved after failed import #" + i);
        check(Arrays.equals(liveSrcBytes, readAllBytes(live.asset(liveSrc))), "old source asset preserved #" + i);
        check(Arrays.equals(liveSlideBytes, readAllBytes(live.asset(liveSlide))), "old slide asset preserved #" + i);
        check(live.asset(altId) == null, "staged alt asset never leaked into live #" + i);
        File[] gens = new File(liveRoot, "generations").listFiles();
        check(gens != null && gens.length == 1, "no leftover staging generation after failed import #" + i);
      }

      // 15. Insufficient disk capacity during import preserves old state
      LocalStore.DiskSpace tinyDisk = new LocalStore.DiskSpace() {
        @Override public long usableBytes(File d) { return LocalStore.DEFAULT_RESERVE_BYTES + 32; }
        @Override public long totalBytes(File d) { return LocalStore.DEFAULT_RESERVE_BYTES * 2; }
      };
      LocalStore tightLive = new LocalStore(liveRoot, new LocalStore.Clock() {
        @Override public long nowMs() { return System.currentTimeMillis(); }
      }, tinyDisk, LocalStore.DEFAULT_RESERVE_BYTES);
      boolean capacityFailed = false;
      try {
        tightLive.importBackup(new ByteArrayInputStream(validAltZip));
      } catch (LocalStore.CapacityException expected) {
        capacityFailed = "storage_full".equals(expected.code);
      }
      check(capacityFailed, "import exceeding available disk must fail with CapacityException");
      check(liveSnapshotJson.equals(tightLive.settings().toString()), "old state preserved after low-disk import");

      // Finally, valid import atomically switches live store to alt state and removes old generation
      live.importBackup(new ByteArrayInputStream(validAltZip));
      check(live.settings().getInt("revision") == 3, "restore advances live revision");
      check(live.asset(altId) != null && Arrays.equals(altBytes, readAllBytes(live.asset(altId))));
      check(live.asset(liveSrc) == null && live.asset(liveSlide) == null, "old assets replaced");
      File[] gensAfter = new File(liveRoot, "generations").listFiles();
      check(gensAfter != null && gensAfter.length == 1, "old generation cleaned up after atomic switch");
    } finally {
      deleteTree(liveDir);
      deleteTree(altDir);
    }
  }

  private static void testTinyZipEntriesBoundedByDiskAndMetadata() throws Exception {
    File dir = tempDir("local-store-tiny-zip-");
    try {
      final File root = new File(dir, "local");
      final long reserve = LocalStore.DEFAULT_RESERVE_BYTES;
      final long[] availableAboveReserve = new long[] { 20L * 1024 * 1024 * 1024 };
      final int[] diskCalls = new int[] { 0 };
      final int[] dropAfterCalls = new int[] { Integer.MAX_VALUE };

      LocalStore.Clock clock = new LocalStore.Clock() {
        @Override public long nowMs() { return 1_700_000_000_000L; }
      };
      LocalStore.DiskSpace controllableDisk = new LocalStore.DiskSpace() {
        @Override public long usableBytes(File d) {
          diskCalls[0]++;
          if (diskCalls[0] >= dropAfterCalls[0]) return reserve - 4096L;
          return reserve + availableAboveReserve[0];
        }
        @Override public long totalBytes(File d) { return 32L * 1024 * 1024 * 1024; }
      };

      LocalStore store = new LocalStore(root, clock, controllableDisk, reserve);
      byte[] liveJpeg = tinyValidJpeg(640, 480, "live");
      String liveId = store.upload(liveJpeg);
      JSONObject liveDisp = store.settings().getJSONObject("display");
      liveDisp.getJSONObject("screensaver").put("background",
          new JSONObject().put("kind", "image").put("assetId", liveId));
      store.patch(new JSONObject().put("expectedRevision", 0).put("display", liveDisp));
      String liveJson = store.settings().toString();

      byte[] tinyJpeg = tinyValidJpeg(16, 16, "");

      // A. Tiny valid JPEGs exhausting disk via block allocation (200 * 4 KiB = 800 KiB > 256 KiB available)
      ByteArrayOutputStream manyTinyDiskZip = new ByteArrayOutputStream();
      try (ZipOutputStream zos = new ZipOutputStream(manyTinyDiskZip)) {
        for (int i = 0; i < 200; i++) {
          zos.putNextEntry(new ZipEntry("assets/" + UUID.randomUUID().toString() + ".jpg"));
          zos.write(tinyJpeg);
          zos.closeEntry();
        }
      }
      availableAboveReserve[0] = 256L * 1024L;
      boolean diskFull = false;
      try {
        store.importBackup(new ByteArrayInputStream(manyTinyDiskZip.toByteArray()));
      } catch (LocalStore.CapacityException e) {
        diskFull = "storage_full".equals(e.code);
      }
      check(diskFull, "many tiny ZIP entries must fail with storage_full under tight disk block budget");
      check(liveJson.equals(store.settings().toString()), "live state preserved after tiny-entry disk full");
      check(new File(root, "generations").listFiles().length == 1, "staging cleaned after tiny-entry disk full");

      // B. Live disk space drops below reserve mid-import during a 400-entry backup
      ByteArrayOutputStream shrinkZip = new ByteArrayOutputStream();
      try (ZipOutputStream zos = new ZipOutputStream(shrinkZip)) {
        for (int i = 0; i < 400; i++) {
          zos.putNextEntry(new ZipEntry("assets/" + UUID.randomUUID().toString() + ".jpg"));
          zos.write(tinyJpeg);
          zos.closeEntry();
        }
      }
      availableAboveReserve[0] = 20L * 1024 * 1024;
      diskCalls[0] = 0;
      dropAfterCalls[0] = 2; // first call at importBackup start, second call at mid-stream probe
      boolean midShrinkFull = false;
      try {
        store.importBackup(new ByteArrayInputStream(shrinkZip.toByteArray()));
      } catch (LocalStore.CapacityException e) {
        midShrinkFull = "storage_full".equals(e.code);
      }
      dropAfterCalls[0] = Integer.MAX_VALUE;
      check(midShrinkFull, "mid-import disk pressure must abort with storage_full");
      check(liveJson.equals(store.settings().toString()), "live state preserved after mid-import disk pressure");
      check(new File(root, "generations").listFiles().length == 1, "staging cleaned after mid-import pressure");

      // C. Small settings.json followed by 5,000 unreferenced tiny JPEGs on huge disk aborts early via byte budget
      availableAboveReserve[0] = 20L * 1024 * 1024 * 1024;
      byte[] paletteSettings = LocalSettingsSchema.defaults().toString().getBytes(StandardCharsets.UTF_8);
      ByteArrayOutputStream unrefFloodZip = new ByteArrayOutputStream();
      try (ZipOutputStream zos = new ZipOutputStream(unrefFloodZip)) {
        zos.putNextEntry(new ZipEntry("settings.json"));
        zos.write(paletteSettings);
        zos.closeEntry();
        for (int i = 0; i < 5000; i++) {
          zos.putNextEntry(new ZipEntry("assets/" + UUID.randomUUID().toString() + ".jpg"));
          zos.write(tinyJpeg);
          zos.closeEntry();
        }
      }
      boolean unrefFloodRejected = false;
      try {
        store.importBackup(new ByteArrayInputStream(unrefFloodZip.toByteArray()));
      } catch (LocalStore.BackupException e) {
        unrefFloodRejected = "invalid_backup".equals(e.code);
      }
      check(unrefFloodRejected, "tiny entry flood past settings.json byte budget must abort early");
      check(liveJson.equals(store.settings().toString()), "live state preserved after settings byte budget abort");
      check(new File(root, "generations").listFiles().length == 1, "staging cleaned after settings byte budget abort");

      // D. Small manifest.json first followed by tiny JPEGs aborts immediately via manifest byte budget
      byte[] emptyManifest = new JSONObject()
          .put("version", 1)
          .put("files", new JSONObject().put("settings.json", sha256LowerHex(paletteSettings)))
          .toString().getBytes(StandardCharsets.UTF_8);
      ByteArrayOutputStream manifestMismatchZip = new ByteArrayOutputStream();
      try (ZipOutputStream zos = new ZipOutputStream(manifestMismatchZip)) {
        zos.putNextEntry(new ZipEntry("manifest.json"));
        zos.write(emptyManifest);
        zos.closeEntry();
        for (int i = 0; i < 50; i++) {
          zos.putNextEntry(new ZipEntry("assets/" + UUID.randomUUID().toString() + ".jpg"));
          zos.write(tinyJpeg);
          zos.closeEntry();
        }
      }
      boolean manifestBudgetRejected = false;
      try {
        store.importBackup(new ByteArrayInputStream(manifestMismatchZip.toByteArray()));
      } catch (LocalStore.BackupException e) {
        manifestBudgetRejected = "invalid_backup".equals(e.code);
      }
      check(manifestBudgetRejected, "tiny entries past manifest.json byte budget must abort immediately");

      // E. Oversized compressed manifest.json, settings.json, and asset in ZIP fail with body_too_large
      byte[] bigManifestPayload = new byte[LocalBackupArchive.MAX_MANIFEST_BYTES + 1];
      Arrays.fill(bigManifestPayload, (byte) ' ');
      ByteArrayOutputStream bigManifestZip = new ByteArrayOutputStream();
      try (ZipOutputStream zos = new ZipOutputStream(bigManifestZip)) {
        zos.putNextEntry(new ZipEntry("manifest.json"));
        zos.write(bigManifestPayload);
        zos.closeEntry();
      }
      boolean bigManifestRejected = false;
      try {
        store.importBackup(new ByteArrayInputStream(bigManifestZip.toByteArray()));
      } catch (LocalStore.BackupException e) {
        bigManifestRejected = "body_too_large".equals(e.code);
      }
      check(bigManifestRejected, "oversized manifest.json must reject with body_too_large");

      byte[] bigSettingsPayload = new byte[LocalSettingsSchema.MAX_SETTINGS_BYTES + 1];
      Arrays.fill(bigSettingsPayload, (byte) ' ');
      ByteArrayOutputStream bigSettingsZip = new ByteArrayOutputStream();
      try (ZipOutputStream zos = new ZipOutputStream(bigSettingsZip)) {
        zos.putNextEntry(new ZipEntry("settings.json"));
        zos.write(bigSettingsPayload);
        zos.closeEntry();
      }
      boolean bigSettingsRejected = false;
      try {
        store.importBackup(new ByteArrayInputStream(bigSettingsZip.toByteArray()));
      } catch (LocalStore.BackupException e) {
        bigSettingsRejected = "body_too_large".equals(e.code);
      }
      check(bigSettingsRejected, "oversized settings.json must reject with body_too_large");

      byte[] bigAssetPayload = new byte[LocalJpeg.MAX_ASSET_BYTES + 1];
      ByteArrayOutputStream bigAssetZip = new ByteArrayOutputStream();
      try (ZipOutputStream zos = new ZipOutputStream(bigAssetZip)) {
        zos.putNextEntry(new ZipEntry("assets/" + UUID.randomUUID().toString() + ".jpg"));
        zos.write(bigAssetPayload);
        zos.closeEntry();
      }
      boolean bigAssetRejected = false;
      try {
        store.importBackup(new ByteArrayInputStream(bigAssetZip.toByteArray()));
      } catch (LocalStore.BackupException e) {
        bigAssetRejected = "body_too_large".equals(e.code);
      }
      check(bigAssetRejected, "oversized asset in ZIP must reject with body_too_large");

      // F. Duplicate assets/ directory (raw ZIP local headers) and oversized entry name fail fast
      byte[] rawDupDirZip = buildRawEmptyLocalEntriesZip("assets/", "assets/");
      boolean dupDirRejected = false;
      try {
        store.importBackup(new ByteArrayInputStream(rawDupDirZip));
      } catch (LocalStore.BackupException e) {
        dupDirRejected = "invalid_backup".equals(e.code) && e.getMessage().contains("Duplicate");
      }
      check(dupDirRejected, "duplicate assets/ directory must reject");

      ByteArrayOutputStream longNameZip = new ByteArrayOutputStream();
      try (ZipOutputStream zos = new ZipOutputStream(longNameZip)) {
        zos.putNextEntry(new ZipEntry("assets/aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa.jpg"));
        zos.closeEntry();
      }
      boolean longNameRejected = false;
      try {
        store.importBackup(new ByteArrayInputStream(longNameZip.toByteArray()));
      } catch (LocalStore.BackupException e) {
        longNameRejected = "invalid_backup".equals(e.code);
      }
      check(longNameRejected, "oversized ZIP entry name must reject");

      // G. Direct patch exceeding MAX_SETTINGS_BYTES fails fast with body_too_large
      JSONArray hugeSlides = new JSONArray();
      for (int i = 0; i < 60_000; i++) {
        hugeSlides.put(liveId);
      }
      JSONObject hugeDisp = store.settings().getJSONObject("display");
      hugeDisp.getJSONObject("screensaver").put("background", new JSONObject()
          .put("kind", "slideshow")
          .put("assetIds", hugeSlides)
          .put("intervalSeconds", 30)
          .put("fit", "cover"));
      boolean hugePatchRejected = false;
      try {
        store.patch(new JSONObject().put("expectedRevision", 1).put("display", hugeDisp));
      } catch (LocalStore.ValidationException e) {
        hugePatchRejected = "body_too_large".equals(e.code);
      }
      check(hugePatchRejected, "patch exceeding MAX_SETTINGS_BYTES must fail with body_too_large");
      check(liveJson.equals(store.settings().toString()), "live state intact after all hostile checks");
      check(Arrays.equals(liveJpeg, readAllBytes(store.asset(liveId))), "live asset intact");
    } finally {
      deleteTree(dir);
    }
  }

  private static void testCrashRecoveryOnStartup() throws Exception {
    File dir = tempDir("local-store-recovery-");
    try {
      File root = new File(dir, "local");
      LocalStore store = new LocalStore(root);
      String id = store.upload(tinyValidJpeg(640, 480, "survive"));
      JSONObject disp = store.settings().getJSONObject("display");
      disp.getJSONObject("screensaver").put("background", new JSONObject().put("kind", "image").put("assetId", id));
      store.patch(new JSONObject().put("expectedRevision", 0).put("display", disp));

      // Plant crashed artifacts
      writeBytes(new File(root, "state.json.tmp"), "{\"generation\":\"g-corrupt\"}".getBytes(StandardCharsets.UTF_8));
      writeBytes(new File(root, "tmp/interrupted-upload.tmp"), new byte[] { 1, 2, 3 });
      File crashedStage = new File(root, "generations/stage-crashed");
      crashedStage.mkdirs();
      writeBytes(new File(crashedStage, "settings.json"), "{}".getBytes(StandardCharsets.UTF_8));
      File deadGen = new File(root, "generations/g-deadbeef");
      deadGen.mkdirs();
      writeBytes(new File(deadGen, "settings.json"), "{}".getBytes(StandardCharsets.UTF_8));
      File activeGenDir = new File(root, "generations/g-00000001");
      writeBytes(new File(activeGenDir, "settings.json.tmp"), "partial".getBytes(StandardCharsets.UTF_8));

      LocalStore recovered = new LocalStore(root);
      check(recovered.settings().getInt("revision") == 1, "active settings survived crash artifacts");
      check(recovered.asset(id) != null, "active asset survived crash artifacts");
      check(!new File(root, "state.json.tmp").exists(), "state.json.tmp cleaned");
      check(!new File(root, "tmp/interrupted-upload.tmp").exists(), "tmp cleaned");
      check(!crashedStage.exists(), "crashed stage cleaned");
      check(!deadGen.exists(), "dead generation cleaned");
      check(!new File(activeGenDir, "settings.json.tmp").exists(), "settings.json.tmp cleaned");
    } finally {
      deleteTree(dir);
    }
  }

  private static void testProgressiveJpegAndManifestOrderAndFrameRegionCompat() throws Exception {
    File srcDir = tempDir("local-store-extra-src-");
    File dstDir = tempDir("local-store-extra-dst-");
    try {
      LocalStore store = new LocalStore(new File(srcDir, "local"));
      // Progressive SOF2 (0xC2) with extra 0xFF fill bytes before marker
      byte[] progressive = new byte[] {
          (byte) 0xFF, (byte) 0xD8,
          (byte) 0xFF, (byte) 0xFF, (byte) 0xC2, 0x00, 0x0B, 0x08,
          0x03, 0x20, // height 800
          0x05, 0x00, // width 1280
          0x01, 0x01, 0x11, 0x00,
          (byte) 0xFF, (byte) 0xD9
      };
      String id = store.upload(progressive);
      JSONObject display = store.settings().getJSONObject("display");
      display.getJSONObject("screensaver").put("background", new JSONObject().put("kind", "image").put("assetId", id));
      JSONObject saved = store.patch(new JSONObject()
          .put("expectedRevision", 0)
          .put("weatherLocation", new JSONObject()
              .put("label", "London, UK")
              .put("latitude", 51.5072)
              .put("longitude", -0.1276)
              .put("timezone", "Europe/London"))
          .put("household", new JSONObject()
              .put("language", "en")
              .put("shortcuts", new JSONArray().put("S1").put("S2").put("S3").put("S4")))
          .put("display", display));

      // Verify FrameRegion compatibility with LocalStore.settings()
      FrameRegion region = FrameRegion.fromSettings(saved);
      check(region.english, "FrameRegion language");
      check("S4".equals(region.shortcut(3, "")), "FrameRegion shortcut");
      check("Europe/London".equals(region.zone.getID()), "FrameRegion timezone");

      // Re-pack backup with manifest.json FIRST + harmless "assets/" directory entry
      ByteArrayOutputStream rawOut = new ByteArrayOutputStream();
      store.exportBackup(rawOut);
      Map<String, byte[]> entries = readZipEntries(rawOut.toByteArray());
      ByteArrayOutputStream reordered = new ByteArrayOutputStream();
      try (ZipOutputStream zos = new ZipOutputStream(reordered)) {
        zos.putNextEntry(new ZipEntry("manifest.json"));
        zos.write(entries.get("manifest.json"));
        zos.closeEntry();
        zos.putNextEntry(new ZipEntry("assets/"));
        zos.closeEntry();
        zos.putNextEntry(new ZipEntry("assets/" + id + ".jpg"));
        zos.write(entries.get("assets/" + id + ".jpg"));
        zos.closeEntry();
        zos.putNextEntry(new ZipEntry("settings.json"));
        zos.write(entries.get("settings.json"));
        zos.closeEntry();
      }
      LocalStore dst = new LocalStore(new File(dstDir, "local"));
      dst.importBackup(new ByteArrayInputStream(reordered.toByteArray()));
      check(dst.settings().getInt("revision") == 1);
      check(Arrays.equals(progressive, readAllBytes(dst.asset(id))));
    } finally {
      deleteTree(srcDir);
      deleteTree(dstDir);
    }
  }

  private static long directoryBytes(File file) {
    if (file == null || !file.exists()) return 0L;
    if (file.isFile()) return file.length();
    long sum = 0L;
    File[] children = file.listFiles();
    if (children != null) {
      for (File c : children) sum += directoryBytes(c);
    }
    return sum;
  }

  private static void writeBytes(File file, byte[] bytes) throws IOException {
    File parent = file.getParentFile();
    if (parent != null && !parent.exists()) parent.mkdirs();
    try (FileOutputStream fos = new FileOutputStream(file)) {
      fos.write(bytes);
    }
  }

  private static Map<String, byte[]> readZipEntries(byte[] zipBytes) throws IOException {
    Map<String, byte[]> entries = new HashMap<String, byte[]>();
    try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
      ZipEntry e;
      byte[] buf = new byte[8192];
      while ((e = zis.getNextEntry()) != null) {
        if (!e.isDirectory()) {
          ByteArrayOutputStream out = new ByteArrayOutputStream();
          int n;
          while ((n = zis.read(buf)) >= 0) out.write(buf, 0, n);
          entries.put(e.getName(), out.toByteArray());
        }
        zis.closeEntry();
      }
    }
    return entries;
  }

  private static byte[] buildZip(Map<String, byte[]> entries) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (ZipOutputStream zos = new ZipOutputStream(out)) {
      for (Map.Entry<String, byte[]> item : entries.entrySet()) {
        zos.putNextEntry(new ZipEntry(item.getKey()));
        zos.write(item.getValue());
        zos.closeEntry();
      }
    }
    return out.toByteArray();
  }

  private static byte[] buildRawEmptyLocalEntriesZip(String... names) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (String name : names) {
      byte[] nb = name.getBytes(StandardCharsets.UTF_8);
      out.write(0x50); out.write(0x4B); out.write(0x03); out.write(0x04);
      out.write(20); out.write(0);
      for (int i = 0; i < 20; i++) out.write(0);
      out.write(nb.length & 0xFF); out.write((nb.length >>> 8) & 0xFF);
      out.write(0); out.write(0);
      out.write(nb, 0, nb.length);
    }
    out.write(0x50); out.write(0x4B); out.write(0x05); out.write(0x06);
    for (int i = 0; i < 18; i++) out.write(0);
    return out.toByteArray();
  }

  private static String sha256LowerHex(byte[] data) throws Exception {
    byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
    StringBuilder sb = new StringBuilder(64);
    for (byte b : digest) {
      sb.append(String.format("%02x", b & 0xFF));
    }
    return sb.toString();
  }
}
