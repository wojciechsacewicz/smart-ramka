package app.smartramka;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.ZipException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class LocalStore {
  static final long DEFAULT_RESERVE_BYTES = 64L * 1024L * 1024L;
  static final long STAGED_ASSET_TTL_MS = 3_600_000L;

  private static final String INITIAL_GENERATION = "g-00000001";
  private static final Pattern GENERATION_NAME = Pattern.compile("^g-[0-9a-f-]{1,64}$");
  private static final int READ_BUFFER_SIZE = 16 * 1024;

  interface Clock {
    long nowMs();
  }

  interface DiskSpace {
    long usableBytes(File dir);
    long totalBytes(File dir);
  }

  private static final Clock SYSTEM_CLOCK = new Clock() {
    @Override public long nowMs() {
      return System.currentTimeMillis();
    }
  };

  private static final DiskSpace SYSTEM_DISK_SPACE = new DiskSpace() {
    @Override public long usableBytes(File dir) {
      return dir.getUsableSpace();
    }
    @Override public long totalBytes(File dir) {
      return dir.getTotalSpace();
    }
  };

  public static final class Conflict extends IOException {
    private static final long serialVersionUID = 1L;
    public final int expectedRevision;
    public final int currentRevision;

    public Conflict(int expectedRevision, int currentRevision) {
      super("settings_conflict: expected revision " + expectedRevision + ", current is " + currentRevision);
      this.expectedRevision = expectedRevision;
      this.currentRevision = currentRevision;
    }

    public Conflict(String message) {
      super(message);
      this.expectedRevision = -1;
      this.currentRevision = -1;
    }
  }

  public static final class ValidationException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;
    public final String code;

    public ValidationException(String code, String message) {
      super(code + ": " + message);
      this.code = code;
    }
  }

  public static final class BackupException extends ZipException {
    private static final long serialVersionUID = 1L;
    public final String code;

    public BackupException(String code, String message) {
      super(code + ": " + message);
      this.code = code;
    }
  }

  public static final class CapacityException extends IOException {
    private static final long serialVersionUID = 1L;
    public final String code;

    public CapacityException(String code, String message) {
      super(code + ": " + message);
      this.code = code;
    }
  }

  private final File rootDir;
  private final File generationsDir;
  private final File tmpDir;
  private final File stateFile;
  private final Clock clock;
  private final DiskSpace diskSpace;
  private final long reserveBytes;

  private boolean initialized;
  private String activeGeneration;
  private JSONObject cachedSettings;
  private Set<String> cachedRetainedIds;
  private final Map<String, Long> stagedAtMs = new HashMap<String, Long>();
  private long nextStagedPruneAtMs = Long.MAX_VALUE;

  public LocalStore(File dir) {
    this(dir, SYSTEM_CLOCK, SYSTEM_DISK_SPACE, DEFAULT_RESERVE_BYTES);
  }

  LocalStore(File dir, Clock clock, DiskSpace diskSpace, long reserveBytes) {
    if (dir == null) throw new IllegalArgumentException("Storage directory required");
    if (clock == null || diskSpace == null) throw new IllegalArgumentException("Clock and DiskSpace required");
    if (reserveBytes < 0L) throw new IllegalArgumentException("Reserve bytes must be non-negative");
    this.rootDir = dir;
    this.generationsDir = new File(dir, "generations");
    this.tmpDir = new File(dir, "tmp");
    this.stateFile = new File(dir, "state.json");
    this.clock = clock;
    this.diskSpace = diskSpace;
    this.reserveBytes = reserveBytes;
  }

  public synchronized JSONObject settings() throws IOException {
    ensureInitializedLocked();
    return LocalSettingsSchema.deepCopy(cachedSettings);
  }

  public synchronized JSONObject patch(JSONObject settingsPatch) throws IOException {
    ensureInitializedLocked();
    JSONObject next = LocalSettingsSchema.applyPatch(cachedSettings, settingsPatch);
    Set<String> prevRetained = cachedRetainedIds;
    Set<String> nextRetained = LocalSettingsSchema.retainedAssetIds(next);

    JSONObject previousEditor = cachedSettings.optJSONObject("slideshowEditor");
    if (previousEditor != null && settingsPatch.has("slideshowEditor")) {
      JSONObject editor = next.optJSONObject("slideshowEditor");
      if (editor == null) {
        throw new ValidationException("slideshow_editor_required", "Remove slides explicitly to clear an album");
      }
      JSONArray slides = previousEditor.optJSONArray("slides");
      JSONArray sources = previousEditor.optJSONArray("sourceAssetIds");
      for (int i = 0; i < slides.length(); i++) {
        JSONObject slide = slides.optJSONObject(i);
        if (!nextRetained.contains(slide.optString("assetId"))) continue;
        JSONArray indices = slide.optJSONArray("sources");
        for (int j = 0; j < indices.length(); j++) {
          if (!nextRetained.contains(sources.optString(indices.optInt(j)))) {
            throw new ValidationException("slideshow_source_missing", "A retained slide would lose its original");
          }
        }
      }
    }

    File assetsDir = activeAssetsDir();
    for (String id : nextRetained) {
      File assetFile = new File(assetsDir, id + ".jpg");
      if (!assetsDir.equals(assetFile.getParentFile()) || !assetFile.isFile() || assetFile.length() == 0L) {
        throw new ValidationException("background_missing", "Referenced asset does not exist: " + id);
      }
    }

    ensureStatePersistedLocked();
    byte[] encoded = next.toString().getBytes(StandardCharsets.UTF_8);
    if (encoded.length > LocalSettingsSchema.MAX_SETTINGS_BYTES) {
      throw new ValidationException("body_too_large", "Settings exceed maximum size");
    }
    writeAtomic(activeSettingsFile(), encoded);
    cachedSettings = next;
    cachedRetainedIds = nextRetained;

    for (String id : nextRetained) {
      stagedAtMs.remove(id);
    }
    for (String id : prevRetained) {
      if (!nextRetained.contains(id)) {
        File obsolete = new File(assetsDir, id + ".jpg");
        if (obsolete.isFile()) obsolete.delete();
        stagedAtMs.remove(id);
      }
    }
    if (stagedAtMs.isEmpty()) {
      nextStagedPruneAtMs = Long.MAX_VALUE;
    }
    pruneExpiredStagedLocked(nextRetained, clock.nowMs());
    return LocalSettingsSchema.deepCopy(cachedSettings);
  }

  public String upload(byte[] jpeg) throws IOException {
    LocalJpeg.validate(jpeg);
    synchronized (this) {
      ensureInitializedLocked();
      File assetsDir = activeAssetsDir();
      ensureDir(assetsDir);
      ensureStatePersistedLocked();

      long now = clock.nowMs();
      pruneExpiredStagedLocked(cachedRetainedIds, now);

      long requiredBytes = LocalBackupArchive.alignedDiskBytes(jpeg.length);
      long usable = Math.max(0L, diskSpace.usableBytes(rootDir));
      if (usable < reserveBytes || usable - reserveBytes < requiredBytes) {
        pruneExpiredStagedFromDiskLocked(cachedRetainedIds, now);
        usable = Math.max(0L, diskSpace.usableBytes(rootDir));
        if (usable < reserveBytes || usable - reserveBytes < requiredBytes) {
          throw new CapacityException("storage_full", "Insufficient disk space preserving safety reserve");
        }
      }

      String id = UUID.randomUUID().toString().toLowerCase(Locale.US);
      File tempFile = new File(tmpDir, "upload-" + id + ".tmp");
      File targetFile = new File(assetsDir, id + ".jpg");
      try {
        try (FileOutputStream fos = new FileOutputStream(tempFile)) {
          fos.write(jpeg);
          fos.flush();
          fos.getFD().sync();
        }
        tempFile.setLastModified(now);
        if (!tempFile.renameTo(targetFile)) {
          throw new IOException("Failed to commit uploaded asset");
        }
        stagedAtMs.put(id, Long.valueOf(now));
        long expiry = stagedExpiryMs(now);
        if (expiry < nextStagedPruneAtMs) nextStagedPruneAtMs = expiry;
        return id;
      } finally {
        if (tempFile.exists()) tempFile.delete();
      }
    }
  }

  public synchronized File asset(String id) {
    if (!LocalSettingsSchema.isValidAssetId(id)) return null;
    try {
      ensureInitializedLocked();
    } catch (IOException e) {
      return null;
    }
    File assetsDir = activeAssetsDir();
    File file = new File(assetsDir, id + ".jpg");
    if (!assetsDir.equals(file.getParentFile()) || !file.isFile()) return null;
    return file;
  }

  public synchronized boolean deleteStaged(String id) {
    if (!LocalSettingsSchema.isValidAssetId(id)) return false;
    try {
      ensureInitializedLocked();
    } catch (IOException e) {
      return false;
    }
    if (cachedRetainedIds.contains(id)) return false;
    File assetsDir = activeAssetsDir();
    File file = new File(assetsDir, id + ".jpg");
    stagedAtMs.remove(id);
    if (stagedAtMs.isEmpty()) nextStagedPruneAtMs = Long.MAX_VALUE;
    return assetsDir.equals(file.getParentFile()) && file.isFile() && file.delete();
  }

  public synchronized JSONObject capacity() {
    try {
      ensureInitializedLocked();
    } catch (IOException ignored) {
      if (!rootDir.exists()) rootDir.mkdirs();
    }
    long usableBytes = Math.max(0L, diskSpace.usableBytes(rootDir));
    long totalBytes = Math.max(0L, diskSpace.totalBytes(rootDir));
    long availableBytes = Math.max(0L, usableBytes - reserveBytes);

    Set<String> retained = cachedRetainedIds != null
        ? cachedRetainedIds
        : Collections.<String>emptySet();
    AssetStats stats = activeGeneration != null ? scanAssetsLocked(retained) : new AssetStats();
    File settingsFile = activeGeneration != null ? activeSettingsFile() : null;
    long settingsBytes = settingsFile != null && settingsFile.isFile() ? settingsFile.length() : 0L;
    long usedBytes = settingsBytes + stats.retainedBytes + stats.stagedBytes;
    long estimatedAdditionalAssets = availableBytes / LocalJpeg.MAX_ASSET_BYTES;

    try {
      return new JSONObject()
          .put("usableBytes", usableBytes)
          .put("totalBytes", totalBytes)
          .put("reserveBytes", reserveBytes)
          .put("availableBytes", availableBytes)
          .put("usedBytes", usedBytes)
          .put("retainedBytes", stats.retainedBytes)
          .put("stagedBytes", stats.stagedBytes)
          .put("retainedAssets", stats.retainedAssets)
          .put("stagedAssets", stats.stagedAssets)
          .put("totalAssets", stats.totalAssets)
          .put("maxAssetBytes", LocalJpeg.MAX_ASSET_BYTES)
          .put("maxImageEdge", LocalJpeg.MAX_IMAGE_EDGE)
          .put("maxImagePixels", LocalJpeg.MAX_IMAGE_PIXELS)
          .put("maxPhotosPerSlide", LocalSettingsSchema.MAX_PHOTOS_PER_SLIDE)
          .put("maxSettingsBytes", LocalSettingsSchema.MAX_SETTINGS_BYTES)
          .put("stagedTtlMs", STAGED_ASSET_TTL_MS)
          .put("estimatedAdditionalAssets", estimatedAdditionalAssets);
    } catch (JSONException e) {
      throw new AssertionError(e);
    }
  }

  public synchronized void exportBackup(OutputStream out) throws IOException {
    if (out == null) throw new IllegalArgumentException("OutputStream required");
    ensureInitializedLocked();
    LocalBackupArchive.writeZip(cachedSettings, activeAssetsDir(), out);
  }

  public synchronized void importBackup(InputStream in) throws IOException {
    if (in == null) throw new IllegalArgumentException("InputStream required");
    ensureInitializedLocked();

    long usableAtStart = Math.max(0L, diskSpace.usableBytes(rootDir));
    long maxStageBytes = usableAtStart - reserveBytes;
    if (maxStageBytes <= 0L) {
      throw new CapacityException("storage_full", "Insufficient disk space for backup import");
    }

    String stageName = "stage-" + UUID.randomUUID().toString().toLowerCase(Locale.US);
    File stageDir = new File(generationsDir, stageName);
    String nextGenName = "g-" + UUID.randomUUID().toString().toLowerCase(Locale.US);
    File nextGenDir = new File(generationsDir, nextGenName);
    File prevGenDir = activeGenerationDir();
    boolean switched = false;

    try {
      JSONObject importedSettings = LocalBackupArchive.stageAndValidateZip(
          in, stageDir, rootDir, diskSpace, reserveBytes, maxStageBytes);

      int liveRevision = cachedSettings.optInt("revision");
      if (liveRevision == Integer.MAX_VALUE) {
        throw new BackupException("revision_overflow", "Cannot advance settings revision");
      }
      if (importedSettings.optInt("revision") <= liveRevision) {
        try {
          importedSettings.put("revision", liveRevision + 1);
        } catch (JSONException e) {
          throw new IOException("Cannot set restore revision", e);
        }
        byte[] encoded = importedSettings.toString().getBytes(StandardCharsets.UTF_8);
        if (encoded.length > LocalSettingsSchema.MAX_SETTINGS_BYTES) {
          throw new BackupException("body_too_large", "Restored settings exceed maximum size");
        }
        File stagedSettings = new File(stageDir, "settings.json");
        long growth = LocalBackupArchive.alignedDiskBytes(encoded.length)
            - LocalBackupArchive.alignedDiskBytes(stagedSettings.length());
        if (growth > 0 && diskSpace.usableBytes(rootDir) - reserveBytes < growth) {
          throw new CapacityException("storage_full", "Insufficient disk space for restored settings");
        }
        try (FileOutputStream out = new FileOutputStream(stagedSettings)) {
          out.write(encoded);
          out.getFD().sync();
        }
      }
      Set<String> importedIds = LocalSettingsSchema.retainedAssetIds(importedSettings);
      long usableAfterStage = Math.max(0L, diskSpace.usableBytes(rootDir));
      if (usableAfterStage < reserveBytes) {
        throw new CapacityException("storage_full", "Insufficient disk space preserving safety reserve");
      }

      if (!stageDir.renameTo(nextGenDir)) {
        throw new IOException("Failed to promote staged backup generation");
      }
      writeStateAtomicLocked(nextGenName);
      activeGeneration = nextGenName;
      cachedSettings = importedSettings;
      cachedRetainedIds = importedIds;
      stagedAtMs.clear();
      nextStagedPruneAtMs = Long.MAX_VALUE;
      switched = true;
    } finally {
      if (!switched) {
        deleteRecursively(stageDir);
        deleteRecursively(nextGenDir);
      }
    }

    if (!prevGenDir.equals(nextGenDir)) {
      deleteRecursively(prevGenDir);
    }
  }

  private void ensureInitializedLocked() throws IOException {
    if (initialized) return;
    ensureDir(rootDir);
    ensureDir(generationsDir);
    ensureDir(tmpDir);

    File staleStateTmp = new File(rootDir, stateFile.getName() + ".tmp");
    if (staleStateTmp.exists()) staleStateTmp.delete();

    cleanDirectoryContents(tmpDir);

    if (stateFile.isFile()) {
      activeGeneration = readGenerationPointer(stateFile);
    } else {
      activeGeneration = INITIAL_GENERATION;
    }

    File[] generations = generationsDir.listFiles();
    if (generations != null) {
      for (File child : generations) {
        if (!activeGeneration.equals(child.getName())) {
          deleteRecursively(child);
        }
      }
    }

    ensureDir(activeAssetsDir());
    File staleSettingsTmp = new File(activeGenerationDir(), "settings.json.tmp");
    if (staleSettingsTmp.exists()) staleSettingsTmp.delete();

    File settingsFile = activeSettingsFile();
    if (settingsFile.isFile()) {
      String text = readFileUtf8(settingsFile, LocalSettingsSchema.MAX_SETTINGS_BYTES);
      cachedSettings = LocalSettingsSchema.parseFullSettings(text);
    } else {
      cachedSettings = LocalSettingsSchema.defaults();
    }

    cachedRetainedIds = LocalSettingsSchema.retainedAssetIds(cachedSettings);
    stagedAtMs.clear();
    nextStagedPruneAtMs = Long.MAX_VALUE;
    pruneExpiredStagedFromDiskLocked(cachedRetainedIds, clock.nowMs());
    initialized = true;
  }

  private void ensureStatePersistedLocked() throws IOException {
    if (!stateFile.isFile()) {
      writeStateAtomicLocked(activeGeneration);
    }
  }

  private void writeStateAtomicLocked(String generation) throws IOException {
    try {
      byte[] bytes = new JSONObject().put("generation", generation).toString().getBytes(StandardCharsets.UTF_8);
      writeAtomic(stateFile, bytes);
    } catch (JSONException e) {
      throw new IOException("Failed to serialize state pointer", e);
    }
  }

  private String readGenerationPointer(File pointerFile) throws IOException {
    String text = readFileUtf8(pointerFile, 4096);
    try {
      JSONObject obj = new JSONObject(text);
      String gen = obj.getString("generation");
      if (!GENERATION_NAME.matcher(gen).matches()) {
        throw new IOException("Invalid generation pointer");
      }
      return gen;
    } catch (JSONException e) {
      throw new IOException("Corrupt state pointer", e);
    }
  }

  private File activeGenerationDir() {
    return new File(generationsDir, activeGeneration);
  }

  private File activeSettingsFile() {
    return new File(activeGenerationDir(), "settings.json");
  }

  private File activeAssetsDir() {
    return new File(activeGenerationDir(), "assets");
  }

  private void pruneExpiredStagedLocked(Set<String> retained, long nowMs) {
    if (stagedAtMs.isEmpty() || nowMs < nextStagedPruneAtMs) return;
    File assetsDir = activeAssetsDir();
    long earliestExpiry = Long.MAX_VALUE;
    Iterator<Map.Entry<String, Long>> it = stagedAtMs.entrySet().iterator();
    while (it.hasNext()) {
      Map.Entry<String, Long> entry = it.next();
      String id = entry.getKey();
      if (retained.contains(id)) {
        it.remove();
        continue;
      }
      long createdAt = entry.getValue().longValue();
      if (nowMs - createdAt >= STAGED_ASSET_TTL_MS) {
        File file = new File(assetsDir, id + ".jpg");
        if (!file.exists() || file.delete()) {
          it.remove();
          continue;
        }
      }
      long expiry = stagedExpiryMs(createdAt);
      if (expiry < earliestExpiry) earliestExpiry = expiry;
    }
    nextStagedPruneAtMs = earliestExpiry;
  }

  private void pruneExpiredStagedFromDiskLocked(Set<String> retained, long nowMs) {
    File assetsDir = activeAssetsDir();
    File[] files = assetsDir.listFiles();
    Map<String, Long> remainingStaged = new HashMap<String, Long>();
    long earliestExpiry = Long.MAX_VALUE;
    if (files != null) {
      for (File file : files) {
        if (!file.isFile()) continue;
        String name = file.getName();
        if (!name.endsWith(".jpg")) {
          file.delete();
          continue;
        }
        String id = name.substring(0, name.length() - 4);
        if (!LocalSettingsSchema.isValidAssetId(id)) {
          file.delete();
          continue;
        }
        if (retained.contains(id)) continue;
        Long recorded = stagedAtMs.get(id);
        long createdAt = recorded != null ? recorded.longValue() : file.lastModified();
        if (nowMs - createdAt >= STAGED_ASSET_TTL_MS) {
          if (file.delete()) {
            continue;
          }
        }
        remainingStaged.put(id, Long.valueOf(createdAt));
        long expiry = stagedExpiryMs(createdAt);
        if (expiry < earliestExpiry) earliestExpiry = expiry;
      }
    }
    stagedAtMs.clear();
    stagedAtMs.putAll(remainingStaged);
    nextStagedPruneAtMs = earliestExpiry;
  }

  private static long stagedExpiryMs(long createdAtMs) {
    return createdAtMs > Long.MAX_VALUE - STAGED_ASSET_TTL_MS
        ? Long.MAX_VALUE
        : createdAtMs + STAGED_ASSET_TTL_MS;
  }

  private AssetStats scanAssetsLocked(Set<String> retained) {
    AssetStats stats = new AssetStats();
    File assetsDir = activeAssetsDir();
    File[] files = assetsDir.listFiles();
    if (files == null) return stats;
    for (File file : files) {
      if (!file.isFile()) continue;
      String name = file.getName();
      if (!name.endsWith(".jpg")) continue;
      String id = name.substring(0, name.length() - 4);
      if (!LocalSettingsSchema.isValidAssetId(id)) continue;
      long len = file.length();
      if (retained.contains(id)) {
        stats.retainedAssets++;
        stats.retainedBytes += len;
      } else {
        stats.stagedAssets++;
        stats.stagedBytes += len;
      }
      stats.totalAssets++;
    }
    return stats;
  }

  private static void writeAtomic(File target, byte[] bytes) throws IOException {
    File parent = target.getParentFile();
    if (parent != null) ensureDir(parent);
    File tmp = new File(parent, target.getName() + ".tmp");
    try (FileOutputStream fos = new FileOutputStream(tmp)) {
      fos.write(bytes);
      fos.flush();
      fos.getFD().sync();
    } catch (IOException e) {
      tmp.delete();
      throw e;
    }
    if (!tmp.renameTo(target)) {
      tmp.delete();
      throw new IOException("Atomic rename failed for " + target.getName());
    }
  }

  private static String readFileUtf8(File file, int maxBytes) throws IOException {
    if (file.length() > maxBytes) {
      throw new ValidationException("body_too_large", "File exceeds maximum allowed size");
    }
    ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(Math.max(256L, file.length()), maxBytes));
    byte[] buf = new byte[READ_BUFFER_SIZE];
    int total = 0;
    try (FileInputStream fis = new FileInputStream(file)) {
      int n;
      while ((n = fis.read(buf)) >= 0) {
        if (n == 0) continue;
        total += n;
        if (total > maxBytes) {
          throw new ValidationException("body_too_large", "File exceeds maximum allowed size");
        }
        out.write(buf, 0, n);
      }
    }
    return new String(out.toByteArray(), StandardCharsets.UTF_8);
  }

  private static void ensureDir(File dir) throws IOException {
    if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
      throw new IOException("Unable to create directory " + dir);
    }
  }

  private static void cleanDirectoryContents(File dir) {
    File[] children = dir.listFiles();
    if (children == null) return;
    for (File child : children) {
      deleteRecursively(child);
    }
  }

  private static void deleteRecursively(File target) {
    if (target == null || !target.exists()) return;
    if (target.isDirectory()) {
      File[] children = target.listFiles();
      if (children != null) {
        for (File child : children) {
          deleteRecursively(child);
        }
      }
    }
    target.delete();
  }

  private static final class AssetStats {
    int retainedAssets;
    int stagedAssets;
    int totalAssets;
    long retainedBytes;
    long stagedBytes;
  }
}
