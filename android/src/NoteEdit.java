package app.smartramka;

import java.io.IOException;
import org.json.JSONException;
import org.json.JSONObject;

final class NoteEdit {
  static FrameModels.SettingsData save(LocalStore store, FrameModels.SettingsData base,
      FrameModels.FrameNote note, String legacyDisplay) throws IOException, JSONException {
    JSONObject snapshot = new JSONObject().put("revision", base.revision).put("display", base.rawDisplay);
    JSONObject patch = FrameModels.withNotePatch(snapshot, note);
    if (base.revision == 0) preserveLegacySleep(patch, legacyDisplay);
    return FrameModels.parseSettings(store.patch(patch));
  }

  private static void preserveLegacySleep(JSONObject patch, String legacyDisplay) {
    if (legacyDisplay == null || legacyDisplay.isEmpty()) return;
    try {
      JSONObject legacySleep = new JSONObject(legacyDisplay).optJSONObject("sleep");
      if (legacySleep != null) {
        patch.getJSONObject("display").put("sleep", new JSONObject(legacySleep.toString()));
      }
    } catch (JSONException ignored) {}
  }
}
