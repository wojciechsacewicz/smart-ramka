package app.smartramka;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.JSONException;
import org.json.JSONObject;

final class LocalBackupArchive {
  static final int MANIFEST_VERSION = 1;
  static final int MAX_MANIFEST_BYTES = 8 * 1024 * 1024;
  static final long DISK_BLOCK_BYTES = 4096L;
  private static final int BUFFER_SIZE = 16 * 1024;
  private static final int MAX_ZIP_ENTRY_NAME_LENGTH = 64;
  private static final long MIN_MANIFEST_OVERHEAD_BYTES = 106L;
  private static final long MIN_MANIFEST_ASSET_ENTRY_BYTES = 117L;
  private static final int DISK_PROBE_ENTRY_INTERVAL = 256;
  private static final long DISK_PROBE_BYTE_INTERVAL = 1024L * 1024L;
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private LocalBackupArchive() {}

  static long alignedDiskBytes(long bytes) {
    if (bytes <= 0L) return DISK_BLOCK_BYTES;
    if (bytes > Long.MAX_VALUE - DISK_BLOCK_BYTES) return Long.MAX_VALUE;
    long rem = bytes % DISK_BLOCK_BYTES;
    return rem == 0L ? bytes : bytes + (DISK_BLOCK_BYTES - rem);
  }

  static void writeZip(JSONObject settings, File assetsDir, OutputStream out) throws IOException {
    if (out == null) throw new IllegalArgumentException("OutputStream required");
    byte[] settingsBytes = settings.toString().getBytes(StandardCharsets.UTF_8);
    if (settingsBytes.length > LocalSettingsSchema.MAX_SETTINGS_BYTES) {
      throw new LocalStore.ValidationException("body_too_large", "Settings exceed maximum size");
    }

    JSONObject manifestFiles = new JSONObject();
    ZipOutputStream zos = new ZipOutputStream(out);
    byte[] buf = new byte[BUFFER_SIZE];

    try {
      zos.setLevel(Deflater.DEFAULT_COMPRESSION);
      zos.putNextEntry(new ZipEntry("settings.json"));
      zos.write(settingsBytes);
      zos.closeEntry();
      manifestFiles.put("settings.json", sha256Hex(settingsBytes));

      TreeSet<String> retained = new TreeSet<String>(LocalSettingsSchema.retainedAssetIds(settings));
      zos.setLevel(Deflater.NO_COMPRESSION);
      for (String id : retained) {
        File assetFile = new File(assetsDir, id + ".jpg");
        if (!assetFile.isFile()) {
          throw new IOException("Missing retained asset during export: " + id);
        }
        String entryName = "assets/" + id + ".jpg";
        zos.putNextEntry(new ZipEntry(entryName));
        MessageDigest md = sha256();
        try (FileInputStream fis = new FileInputStream(assetFile)) {
          int n;
          while ((n = fis.read(buf)) >= 0) {
            if (n > 0) {
              md.update(buf, 0, n);
              zos.write(buf, 0, n);
            }
          }
        }
        zos.closeEntry();
        manifestFiles.put(entryName, toLowerHex(md.digest()));
      }

      JSONObject manifest = new JSONObject();
      manifest.put("version", MANIFEST_VERSION);
      manifest.put("files", manifestFiles);
      byte[] manifestBytes = manifest.toString().getBytes(StandardCharsets.UTF_8);
      if (manifestBytes.length > MAX_MANIFEST_BYTES) {
        throw new LocalStore.ValidationException("body_too_large", "Backup manifest exceeds maximum size");
      }

      zos.setLevel(Deflater.DEFAULT_COMPRESSION);
      zos.putNextEntry(new ZipEntry("manifest.json"));
      zos.write(manifestBytes);
      zos.closeEntry();
      zos.finish();
      out.flush();
    } catch (JSONException e) {
      throw new IOException("Failed to serialize backup manifest", e);
    }
  }

  static JSONObject stageAndValidateZip(
      InputStream in,
      File stageDir,
      File diskRootDir,
      LocalStore.DiskSpace diskSpace,
      long reserveBytes,
      long initialMaxStageBytes) throws IOException {
    if (in == null) throw new IllegalArgumentException("InputStream required");
    File stageAssetsDir = new File(stageDir, "assets");
    if (!stageAssetsDir.mkdirs() && !stageAssetsDir.isDirectory()) {
      throw new IOException("Unable to create backup staging directory");
    }

    File manifest = new File(stageDir, "manifest.json");
    File settingsFile = new File(stageDir, "settings.json");
    Map<String, String> extractedHashes = new HashMap<>();
    class Staging implements LocalZipStreamValidator.EntryConsumer {
      long budget = initialMaxStageBytes;
      long allocated;
      long sinceProbe;
      int entries;
      int assets;

      @Override public void onEntry(String name,
          LocalZipStreamValidator.PayloadReader payload) throws IOException {
        if ("assets/".equals(name)) {
          payload.readPayload(null, 0);
          return;
        }
        File target;
        int limit;
        if ("manifest.json".equals(name)) {
          target = manifest;
          limit = MAX_MANIFEST_BYTES;
        } else if ("settings.json".equals(name)) {
          target = settingsFile;
          limit = LocalSettingsSchema.MAX_SETTINGS_BYTES;
        } else if (name.startsWith("assets/") && name.endsWith(".jpg")
            && LocalSettingsSchema.isValidAssetId(name.substring(7, name.length() - 4))) {
          target = new File(stageAssetsDir, name.substring(7));
          limit = LocalJpeg.MAX_ASSET_BYTES;
          assets++;
          checkSettingsByteBudget(assets, settingsFile.exists() ? settingsFile.length()
              : LocalSettingsSchema.MAX_SETTINGS_BYTES, settingsFile.exists());
          checkManifestByteBudget(assets, manifest.exists() ? manifest.length()
              : MAX_MANIFEST_BYTES, manifest.exists());
        } else {
          throw invalidBackup("Unexpected ZIP entry: " + name);
        }
        if (entries >= DISK_PROBE_ENTRY_INTERVAL || sinceProbe >= DISK_PROBE_BYTE_INTERVAL) {
          budget = refreshStageBudget(diskSpace, diskRootDir, reserveBytes, budget, allocated);
          entries = 0;
          sinceProbe = 0;
        }
        long remaining = budget - allocated;
        remaining -= remaining % DISK_BLOCK_BYTES;
        if (remaining < DISK_BLOCK_BYTES) throw storageFull();
        MessageDigest digest = sha256();
        try (FileOutputStream out = new FileOutputStream(target)) {
          final long capacity = remaining;
          payload.readPayload(new LocalZipStreamValidator.ByteSink() {
            long written;
            @Override public void write(byte[] bytes, int offset, int length) throws IOException {
              written += length;
              if (written > capacity) throw storageFull();
              out.write(bytes, offset, length);
              digest.update(bytes, offset, length);
            }
          }, limit);
          if (!target.equals(manifest)) out.getFD().sync();
        }
        long size = target.length();
        allocated += alignedDiskBytes(size);
        sinceProbe += alignedDiskBytes(size);
        entries++;
        if (target.equals(manifest)) {
          checkManifestByteBudget(assets, size, true);
          return;
        }
        if (target.equals(settingsFile)) {
          checkSettingsByteBudget(assets, size, true);
        } else {
          try {
            LocalJpeg.validate(target);
          } catch (LocalStore.ValidationException e) {
            throw new LocalStore.BackupException(e.code, e.getMessage());
          }
        }
        extractedHashes.put(name, toLowerHex(digest.digest()));
      }
    }
    LocalZipStreamValidator.streamAndValidate(in, MAX_ZIP_ENTRY_NAME_LENGTH, new Staging());
    if (!manifest.isFile() || !settingsFile.isFile()) throw invalidBackup("Missing backup metadata");
    LocalZipStreamValidator.verifyManifestFileStreamed(
        manifest, MANIFEST_VERSION, extractedHashes.size(), (name, hash) -> {
          String actual = extractedHashes.get(name);
          if (!constantTimeEquals(hash, actual)) throw invalidBackup("Checksum mismatch for " + name);
          extractedHashes.put(name, null);
        });
    if (!manifest.delete()) throw new IOException("Unable to remove staged manifest");

    String settingsText = readFileUtf8(settingsFile, LocalSettingsSchema.MAX_SETTINGS_BYTES);
    JSONObject settings;
    try {
      settings = LocalSettingsSchema.parseFullSettings(settingsText);
    } catch (LocalStore.ValidationException e) {
      throw new LocalStore.BackupException(e.code, e.getMessage());
    }

    Set<String> retained = LocalSettingsSchema.retainedAssetIds(settings);
    for (String id : retained) {
      if (!extractedHashes.containsKey("assets/" + id + ".jpg")) {
        throw new LocalStore.BackupException("background_missing", "Backup missing referenced asset: " + id);
      }
    }
    for (String entryPath : extractedHashes.keySet()) {
      if (entryPath.startsWith("assets/") && entryPath.endsWith(".jpg")) {
        String id = entryPath.substring("assets/".length(), entryPath.length() - ".jpg".length());
        if (!retained.contains(id)) {
          throw invalidBackup("Backup contains unreferenced asset: " + entryPath);
        }
      }
    }

    byte[] normalizedBytes = settings.toString().getBytes(StandardCharsets.UTF_8);
    if (normalizedBytes.length > LocalSettingsSchema.MAX_SETTINGS_BYTES) {
      throw new LocalStore.BackupException("body_too_large", "Normalized settings exceed maximum size");
    }
    long growth = alignedDiskBytes(normalizedBytes.length) - alignedDiskBytes(settingsFile.length());
    if (growth > 0 && diskSpace.usableBytes(diskRootDir) - reserveBytes < growth) throw storageFull();
    writeFileSynced(settingsFile, normalizedBytes);
    return settings;
  }

  private static void checkSettingsByteBudget(int assetCount, long budgetBytes, boolean exactSettingsSize)
      throws LocalStore.BackupException {
    long minRequired = (long) assetCount * LocalSettingsSchema.MIN_UUID_JSON_BYTES;
    if (minRequired > budgetBytes) {
      if (exactSettingsSize) {
        throw invalidBackup("Backup contains more assets than settings.json can reference");
      }
      throw new LocalStore.BackupException(
          "body_too_large", "Backup asset metadata exceeds settings size budget");
    }
  }

  private static void checkManifestByteBudget(int assetCount, long budgetBytes, boolean exactManifestSize)
      throws LocalStore.BackupException {
    long minRequired = MIN_MANIFEST_OVERHEAD_BYTES + (long) assetCount * MIN_MANIFEST_ASSET_ENTRY_BYTES;
    if (minRequired > budgetBytes) {
      if (exactManifestSize) {
        throw invalidBackup("Backup file set does not match manifest");
      }
      throw new LocalStore.BackupException(
          "body_too_large", "Backup asset metadata exceeds manifest size budget");
    }
  }

  private static long refreshStageBudget(
      LocalStore.DiskSpace diskSpace,
      File diskRootDir,
      long reserveBytes,
      long currentMaxStageBytes,
      long totalAllocatedBytes) throws LocalStore.CapacityException {
    long liveUsable = Math.max(0L, diskSpace.usableBytes(diskRootDir));
    if (liveUsable < reserveBytes) {
      throw new LocalStore.CapacityException(
          "storage_full", "Insufficient disk space preserving safety reserve");
    }
    long liveRemaining = liveUsable - reserveBytes;
    long liveMaxStage = totalAllocatedBytes > Long.MAX_VALUE - liveRemaining
        ? Long.MAX_VALUE
        : totalAllocatedBytes + liveRemaining;
    return Math.min(currentMaxStageBytes, liveMaxStage);
  }

  private static byte[] readBoundedBytes(InputStream in, int maxBytes, byte[] buf) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(4096, maxBytes));
    int total = 0;
    int n;
    while ((n = in.read(buf)) >= 0) {
      if (n == 0) continue;
      total += n;
      if (total > maxBytes) {
        throw new LocalStore.BackupException("body_too_large", "Backup entry exceeds size limit");
      }
      out.write(buf, 0, n);
    }
    return out.toByteArray();
  }

  private static String readFileUtf8(File file, int maxBytes) throws IOException {
    long size = file.length();
    if (size > maxBytes) {
      throw new LocalStore.BackupException("body_too_large", "Settings exceed maximum size");
    }
    byte[] buf = new byte[BUFFER_SIZE];
    try (FileInputStream fis = new FileInputStream(file)) {
      return new String(readBoundedBytes(fis, maxBytes, buf), StandardCharsets.UTF_8);
    }
  }

  private static void writeFileSynced(File file, byte[] bytes) throws IOException {
    try (FileOutputStream fos = new FileOutputStream(file)) {
      fos.write(bytes);
      fos.flush();
      fos.getFD().sync();
    }
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  static String sha256Hex(byte[] data) {
    MessageDigest md = sha256();
    md.update(data);
    return toLowerHex(md.digest());
  }

  private static String toLowerHex(byte[] digest) {
    char[] chars = new char[digest.length * 2];
    for (int i = 0; i < digest.length; i++) {
      int v = digest[i] & 0xFF;
      chars[i * 2] = HEX[v >>> 4];
      chars[i * 2 + 1] = HEX[v & 0x0F];
    }
    return new String(chars);
  }

  private static boolean constantTimeEquals(String a, String b) {
    if (a == null || b == null || a.length() != b.length()) return false;
    int diff = 0;
    for (int i = 0; i < a.length(); i++) {
      diff |= a.charAt(i) ^ b.charAt(i);
    }
    return diff == 0;
  }

  private static LocalStore.BackupException invalidBackup(String detail) {
    return new LocalStore.BackupException("invalid_backup", detail);
  }

  private static LocalStore.CapacityException storageFull() {
    return new LocalStore.CapacityException("storage_full", "Insufficient disk space for backup import");
  }

}
