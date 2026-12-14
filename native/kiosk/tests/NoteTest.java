package app.smartramka;

import org.json.JSONObject;

public final class NoteTest {
  public static void main(String[] args) throws Exception {
    for (String expiry : new String[] { null, "2030-01-01T10:00:00.000Z" }) {
      for (boolean drawing : new boolean[] { true, false }) {
        CloudApiClient.FrameNote note = new CloudApiClient.FrameNote(
            drawing ? null : "Pranie do wyjęcia", drawing ? "data:image/png;base64,AAAA" : null, expiry);
        JSONObject wire = new JSONObject(note.toJson().toString());
        if (!wire.has("expiresAt") || (expiry == null ? !wire.isNull("expiresAt") : !expiry.equals(wire.getString("expiresAt"))))
          throw new AssertionError(wire);
        if (!wire.has(drawing ? "drawing" : "text") || wire.length() != 2) throw new AssertionError(wire);
      }
    }
    System.out.println("Permanent and timed note payloads passed");
  }
}
