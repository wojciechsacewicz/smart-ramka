package app.smartramka;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Comparator;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.json.JSONObject;

public final class DrawingBackupTest {
  private static JSONObject saver(JSONObject settings) throws Exception {
    return settings.getJSONObject("display").getJSONObject("screensaver");
  }

  private static String url(byte[] png) {
    return DrawingLimits.PREFIX + Base64.getEncoder().encodeToString(png);
  }

  public static void main(String[] args) throws Exception {
    Path root = Files.createTempDirectory("drawing-import-");
    try {
      LocalStore store = new LocalStore(root.toFile());
      ByteArrayOutputStream png = new ByteArrayOutputStream();
      ImageIO.write(new BufferedImage(1024, 1024, BufferedImage.TYPE_INT_ARGB), "png", png);
      String drawing = url(png.toByteArray());
      JSONObject settings = store.settings();
      saver(settings).put("note", new JSONObject().put("drawing", drawing).put("expiresAt", JSONObject.NULL));
      ByteArrayOutputStream backup = new ByteArrayOutputStream();
      LocalBackupArchive.writeZip(settings, root.toFile(), backup);
      store.importBackup(new ByteArrayInputStream(backup.toByteArray()));
      JSONObject imported = store.settings();
      if (!drawing.equals(saver(imported).getJSONObject("note").getString("drawing"))) throw new AssertionError();
      store.patch(new JSONObject().put("expectedRevision", imported.getInt("revision"))
          .put("display", imported.getJSONObject("display")));
      JSONObject live = store.settings();

      byte[] corrupt = png.toByteArray();
      ByteBuffer bytes = ByteBuffer.wrap(corrupt);
      int length = bytes.getInt(33);
      corrupt[41] ^= 1;
      String badCrc = url(corrupt);
      CRC32 crc = new CRC32();
      crc.update(corrupt, 37, length + 4);
      bytes.putInt(41 + length, (int) crc.getValue());
      for (String invalid : new String[] {DrawingLimits.PREFIX + "AAAA", drawing + "!", badCrc, url(corrupt), "invalid"}) {
        saver(settings).getJSONObject("note").put("text", "Keep drawing").put("drawing", invalid);
        backup.reset();
        LocalBackupArchive.writeZip(settings, root.toFile(), backup);
        try {
          store.importBackup(new ByteArrayInputStream(backup.toByteArray()));
          throw new AssertionError("Invalid drawing accepted");
        } catch (LocalStore.BackupException expected) {
          if (!expected.getMessage().contains("note.drawing")) throw expected;
        }
        if (!live.similar(store.settings()) || !live.similar(new LocalStore(root.toFile()).settings()))
          throw new AssertionError("Failed import changed live settings");
      }
      checkStaleEdits(root, store, drawing);
    } finally {
      try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
        for (Path path : paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.delete(path);
      }
    }
  }

  private static void checkStaleEdits(Path root, LocalStore store, String drawing) throws Exception {
    FrameModels.FrameNote draft = new FrameModels.FrameNote("Draft", null, null);
    for (int offset : new int[] {0, 1}) {
      JSONObject archive = store.settings();
      FrameModels.SettingsData opened = FrameModels.parseSettings(archive);
      archive.put("revision", opened.revision - offset);
      JSONObject restored = new JSONObject().put("text", "Restored").put("drawing", drawing)
          .put("expiresAt", JSONObject.NULL);
      saver(archive).put("note", restored);
      ByteArrayOutputStream backup = new ByteArrayOutputStream();
      LocalBackupArchive.writeZip(archive, root.toFile(), backup);
      store.importBackup(new ByteArrayInputStream(backup.toByteArray()));
      JSONObject imported = store.settings();
      for (FrameModels.FrameNote edit : new FrameModels.FrameNote[] {draft, null}) {
        expectConflict(store, opened, edit);
        store = new LocalStore(root.toFile());
        JSONObject reopened = store.settings();
        if (!imported.similar(reopened) || !restored.similar(saver(reopened).getJSONObject("note")))
          throw new AssertionError("Stale edit changed restored note or drawing");
      }
      FrameModels.SettingsData refreshed = FrameModels.parseSettings(store.settings());
      JSONObject panel = store.patch(FrameModels.withNotePatch(store.settings(),
          new FrameModels.FrameNote("Phone", null, null)));
      expectConflict(store, refreshed, draft);
      expectConflict(store, refreshed, null);
      if (!panel.similar(store.settings())) throw new AssertionError("Phone edit lost");
      FrameModels.SettingsData saved = NoteEdit.save(store, FrameModels.parseSettings(panel), draft, null);
      if (!"Draft".equals(saved.note.text)) throw new AssertionError("Fresh save failed");
      NoteEdit.save(store, saved, null, null);
      if (!saver(new LocalStore(root.toFile()).settings()).isNull("note"))
        throw new AssertionError("Fresh clear failed");
    }
  }

  private static void expectConflict(LocalStore store, FrameModels.SettingsData opened,
      FrameModels.FrameNote edit) throws Exception {
    try {
      NoteEdit.save(store, opened, edit, null);
      throw new AssertionError("Stale edit accepted");
    } catch (LocalStore.Conflict expected) {
      if (expected.expectedRevision != opened.revision) throw expected;
    }
  }
}
