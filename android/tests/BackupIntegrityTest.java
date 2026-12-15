package app.smartramka;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.JSONObject;

public final class BackupIntegrityTest {
  public static void main(String[] args) throws Exception {
    File dir = Files.createTempDirectory("backup-integrity").toFile();
    try {
      LocalStore source = new LocalStore(new File(dir, "source"));
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      source.exportBackup(out);
      byte[] zip = out.toByteArray();
      int end = zip.length - 22;
      int cd = little(zip).getInt(end + 16);
      File root = new File(dir, "target");
      LocalStore target = new LocalStore(root);
      byte[] photo = {-1,-40,-1,-64,0,11,8,0,16,0,16,1,1,17,0,-1,-39};
      String id = target.upload(photo);
      JSONObject display = target.settings().getJSONObject("display");
      display.getJSONObject("screensaver").put("background",
          new JSONObject().put("kind", "image").put("assetId", id));
      target.patch(new JSONObject().put("expectedRevision", 0).put("display", display));
      String before = target.settings().toString();
      byte[] wide = zip64(zip, cd, end);
      for (byte[] bad : new byte[][] {
          Arrays.copyOf(zip, cd), Arrays.copyOf(zip, end), Arrays.copyOf(zip, zip.length - 1),
          Arrays.copyOf(zip, zip.length + 1), flip(zip, cd - 12), flip(zip, cd),
          flip(zip, cd + 8), flip(zip, cd + 16), flip(zip, cd + 20), flip(zip, cd + 42),
          flip(zip, cd + 46), flip(zip, end + 10), flip(zip, end + 16),
          flip(wide, end + 48), flip(wide, end + 64), padded(source, 8388609)
      }) {
        try {
          target.importBackup(new ByteArrayInputStream(bad));
          throw new AssertionError("Corrupt backup accepted");
        } catch (LocalStore.BackupException expected) {
          if (new File(root, "generations").list().length != 1) throw new AssertionError("Stage leaked");
          assertState(target, before, id, photo);
          target = new LocalStore(root);
          assertState(target, before, id, photo);
        }
      }
      for (byte[] valid : new byte[][] {zip, wide, padded(source, 8388608)}) {
        assertRestore(target, root, source, valid, id);
      }
      int newerRevision = target.settings().getInt("revision") + 2;
      for (int revision = source.settings().getInt("revision"); revision < newerRevision; revision++) {
        source.patch(new JSONObject().put("expectedRevision", revision)
            .put("display", source.settings().getJSONObject("display")));
      }
      assertRestore(target, root, source, padded(source, 0), id);
      System.out.println("Backup integrity passed");
    } finally {
      delete(dir);
    }
  }

  private static void assertRestore(LocalStore target, File root, LocalStore source,
      byte[] valid, String previousId) throws Exception {
    JSONObject expected = source.settings();
    expected.put("revision", Math.max(expected.getInt("revision"), target.settings().getInt("revision") + 1));
    target.importBackup(new ByteArrayInputStream(valid) {
      @Override public synchronized int read(byte[] b, int off, int len) {
        return super.read(b, off, Math.min(len, 7));
      }
    });
    assertState(target, expected.toString(), previousId, null);
    assertState(new LocalStore(root), expected.toString(), previousId, null);
  }

  private static void assertState(LocalStore store, String settings, String id, byte[] photo) throws Exception {
    File asset = store.asset(id);
    if (!settings.equals(store.settings().toString())
        || !Arrays.equals(photo, asset == null ? null : Files.readAllBytes(asset.toPath()))) {
      throw new AssertionError("Unexpected settings or asset after restore");
    }
  }

  private static byte[] padded(LocalStore source, int length) throws Exception {
    byte[] settings = source.settings().toString().getBytes("UTF-8");
    byte[] manifest = ("{\"version\":1,\"files\":{\"settings.json\":\""
        + LocalBackupArchive.sha256Hex(settings) + "\"}}").getBytes("UTF-8");
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
      zip.putNextEntry(new ZipEntry("manifest.json"));
      zip.write(manifest);
      byte[] spaces = new byte[8192];
      Arrays.fill(spaces, (byte) ' ');
      for (int n = length - manifest.length; n > 0; n -= spaces.length) {
        zip.write(spaces, 0, Math.min(n, spaces.length));
      }
      zip.putNextEntry(new ZipEntry("settings.json"));
      zip.write(settings);
    }
    return bytes.toByteArray();
  }

  private static ByteBuffer little(byte[] bytes) {
    return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
  }

  private static byte[] zip64(byte[] zip, int cd, int end) {
    ByteBuffer result = little(new byte[zip.length + 76]);
    result.put(zip, 0, end).putInt(0x06064b50).putLong(44).putShort((short)45).putShort((short)45)
        .putLong(0).putLong(2).putLong(2).putLong(end - cd).putLong(cd)
        .putInt(0x07064b50).putInt(0).putLong(end).putInt(1)
        .put(zip, end, 8).putInt(-1).putLong(-1).putShort((short)0);
    return result.array();
  }

  private static byte[] flip(byte[] zip, int offset) {
    byte[] copy = zip.clone();
    copy[offset] ^= 1;
    return copy;
  }

  private static void delete(File file) throws Exception {
    if (file.isDirectory()) for (File child : file.listFiles()) delete(child);
    Files.delete(file.toPath());
  }
}
