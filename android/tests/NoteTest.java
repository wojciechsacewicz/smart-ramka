package app.smartramka;

import org.json.JSONObject;

public final class NoteTest {
  public static void main(String[] args) throws Exception {
    java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
    javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(420, 420, java.awt.image.BufferedImage.TYPE_INT_ARGB), "png", png);
    byte[] bytes = png.toByteArray();
    String drawingUrl = DrawingLimits.PREFIX + java.util.Base64.getEncoder().encodeToString(bytes);
    if (!DrawingLimits.acceptsUrl(drawingUrl) || !DrawingLimits.acceptsPng(bytes)
        || DrawingLimits.acceptsUrl(DrawingLimits.PREFIX + "A".repeat(120000))
        || DrawingLimits.acceptsPng(java.util.Arrays.copyOf(bytes, bytes.length - 1))) throw new AssertionError("PNG limits");
    for (int[] size : new int[][] {{0, 420}, {2049, 1}, {1, 2049}, {1025, 1024}, {65536, 65536}, {-1, 1}}) {
      java.nio.ByteBuffer.wrap(bytes).putInt(16, size[0]).putInt(20, size[1]);
      java.util.zip.CRC32 crc = new java.util.zip.CRC32();
      crc.update(bytes, 12, 17);
      java.nio.ByteBuffer.wrap(bytes).putInt(29, (int) crc.getValue());
      if (DrawingLimits.acceptsPng(bytes)) throw new AssertionError(java.util.Arrays.toString(size));
    }
    for (String expiry : new String[] { null, "2030-01-01T10:00:00.000Z" }) {
      for (boolean drawing : new boolean[] { true, false }) {
        FrameModels.FrameNote note = new FrameModels.FrameNote(
            drawing ? null : "Pranie do wyjęcia", drawing ? drawingUrl : null, expiry);
        JSONObject wire = new JSONObject(note.toJson().toString());
        if (!wire.has("expiresAt") || (expiry == null ? !wire.isNull("expiresAt") : !expiry.equals(wire.getString("expiresAt"))))
          throw new AssertionError(wire);
        if (!wire.has(drawing ? "drawing" : "text") || wire.length() != 2) throw new AssertionError(wire);
      }
    }

    JSONObject base = new JSONObject(
        "{\"revision\":4,\"display\":{\"sleep\":{\"enabled\":true,\"startMinute\":1320,\"endMinute\":420,\"timezone\":\"Europe/Warsaw\"},"
            + "\"screensaver\":{\"enabled\":true,\"idleMinutes\":1,\"background\":{\"kind\":\"palette\",\"palette\":\"dark\"}}}}");
    FrameModels.FrameNote note = new FrameModels.FrameNote("Obiad w piekarniku", null, null);
    JSONObject patch = FrameModels.withNotePatch(base, note);
    if (patch.getInt("expectedRevision") != 4
        || !"Obiad w piekarniku".equals(patch.getJSONObject("display").getJSONObject("screensaver").getJSONObject("note").getString("text"))
        || base.getJSONObject("display").getJSONObject("screensaver").has("note")) {
      throw new AssertionError("Invalid note patch payload: " + patch);
    }

    JSONObject clearPatch = FrameModels.withNotePatch(base, null);
    if (!clearPatch.getJSONObject("display").getJSONObject("screensaver").isNull("note")) {
      throw new AssertionError("Clear note patch must set note to null");
    }
    System.out.println("Permanent, timed and CAS note patch payloads passed");
  }
}
