package app.smartramka;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;

final class BackupConfirmDialog {
  interface Callback {
    void onApprove();
    void onDeny();
  }

  private final AlertDialog dialog;
  private boolean decided;

  BackupConfirmDialog(Activity activity, PanelAuth.BackupActionView action, Callback callback) {
    boolean isRestore = action.kind == PanelAuth.BackupKind.RESTORE;
    LinearLayout body = new LinearLayout(activity);
    body.setOrientation(LinearLayout.VERTICAL);
    body.setGravity(Gravity.CENTER);
    body.setPadding(32, 20, 32, 16);

    TextView message = new TextView(activity);
    message.setTextSize(20);
    message.setTextColor(Color.WHITE);
    message.setGravity(Gravity.CENTER);
    if (isRestore) {
      String size = formatSize(action.sizeBytes);
      String name = action.filename != null && !action.filename.isEmpty() ? "\n" + action.filename + " (" + size + ")" : "\n" + size;
      message.setText(FrameRegion.text(
          "Telefon prosi o przywrócenie kopii zapasowej. Zastąpi to obecne ustawienia i zdjęcia." + name,
          "Your phone requested a backup restore. This will replace current settings and photos." + name));
    } else {
      message.setText(FrameRegion.text(
          "Telefon prosi o pobranie kopii zapasowej ustawień i zdjęć z ramki.",
          "Your phone requested a backup download of frame settings and photos."));
    }
    body.addView(message);

    String title = isRestore
        ? FrameRegion.text("Przywrócić kopię zapasową?", "Restore backup?")
        : FrameRegion.text("Pobrać kopię zapasową?", "Download backup?");
    String positive = isRestore
        ? FrameRegion.text("Przywróć", "Restore")
        : FrameRegion.text("Zezwól", "Allow");

    dialog = new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle(title)
        .setView(body)
        .setPositiveButton(positive, (d, which) -> {
          if (!decided) {
            decided = true;
            callback.onApprove();
          }
        })
        .setNegativeButton(FrameRegion.text("Anuluj", "Cancel"), (d, which) -> {
          if (!decided) {
            decided = true;
            callback.onDeny();
          }
        })
        .create();
    dialog.setOnDismissListener(d -> {
      if (!decided) {
        decided = true;
        callback.onDeny();
      }
    });
  }

  void show() {
    FrameDialog.show(dialog, false);
  }

  void dismiss() {
    decided = true;
    if (dialog.isShowing()) {
      dialog.dismiss();
    }
  }

  static String formatSize(long bytes) {
    if (bytes < 1024L) return bytes + " B";
    if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
    return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
  }
}
