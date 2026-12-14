package app.smartramka;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import org.json.JSONArray;
import org.json.JSONObject;

final class PairingDialog {
  private final AlertDialog dialog;
  private final CloudApiClient api;
  private final ExecutorService io;
  private final Handler handler;
  private final ImageView qr;
  private final TextView message;
  private final Runnable poll = () -> request("");
  private String path;
  private boolean approved;
  private boolean approving;

  PairingDialog(Activity activity, CloudApiClient api, ExecutorService io, Handler handler) {
    this.api = api;
    this.io = io;
    this.handler = handler;
    LinearLayout body = new LinearLayout(activity);
    body.setOrientation(LinearLayout.VERTICAL);
    body.setGravity(android.view.Gravity.CENTER);
    body.setPadding(32, 20, 32, 16);
    qr = new ImageView(activity);
    qr.setScaleType(ImageView.ScaleType.CENTER);
    qr.setVisibility(View.GONE);
    body.addView(qr, 360, 360);
    message = new TextView(activity);
    message.setTextSize(22);
    message.setTextColor(Color.WHITE);
    message.setPadding(0, 20, 0, 0);
    message.setGravity(android.view.Gravity.CENTER);
    message.setText(FrameRegion.text("Przygotowuję kod QR…", "Preparing QR code…"));
    body.addView(message);
    dialog = new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle(FrameRegion.text("Połącz telefon", "Connect phone")).setView(body)
        .setPositiveButton(FrameRegion.text("Kody są zgodne", "Codes match"), null)
        .setNegativeButton(FrameRegion.text("Anuluj", "Cancel"), null).create();
    dialog.setOnDismissListener(d -> {
      handler.removeCallbacks(poll);
      if (path != null && !approved && !io.isShutdown()) revoke(path);
    });
  }

  void show() {
    FrameDialog.show(dialog, false);
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setVisibility(View.GONE);
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
      approving = true;
      handler.removeCallbacks(poll);
      dialog.setCancelable(false);
      dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
      v.setVisibility(View.GONE);
      message.setText(FrameRegion.text("Łączenie…", "Connecting…"));
      request("/approve");
    });
    request("");
  }

  void dismiss() { dialog.dismiss(); }

  private void revoke(String idPath) {
    io.execute(() -> {
      try { api.pairing(idPath + "/revoke", true); }
      catch (Exception ignored) { android.util.Log.w("Pairing", "Revoke failed"); }
    });
  }

  private void request(String action) {
    String current = path;
    io.execute(() -> {
      try {
        JSONObject data = api.pairing(current == null ? "" : current + action, current == null || !action.isEmpty());
        String idPath = "/" + data.getString("id");
        Bitmap bitmap = current == null ? renderQr(data.getJSONArray("qrRows")) : null;
        handler.post(() -> {
          if (!dialog.isShowing()) {
            if (current == null && !io.isShutdown()) revoke(idPath);
            return;
          }
          if (approving && action.isEmpty()) return;
          path = idPath;
          if (bitmap != null) qr.setImageBitmap(bitmap);
          update(data.optString("status"), data.optString("comparisonCode"));
        });
      } catch (Exception e) {
        handler.post(() -> {
          if (dialog.isShowing() && (!approving || !action.isEmpty())) update("error", "");
        });
      }
    });
  }

  private void update(String status, String code) {
    qr.setVisibility("pending".equals(status) ? View.VISIBLE : View.GONE);
    boolean claimed = "claimed".equals(status) && code.matches("[0-9]{6}");
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setVisibility(claimed ? View.VISIBLE : View.GONE);
    if ("pending".equals(status) || claimed) {
      message.setText(claimed ? FrameRegion.text("Porównaj kod z telefonem\n", "Compare with your phone\n") + code : FrameRegion.text("Zeskanuj kod aparatem telefonu", "Scan the code with your phone"));
      handler.postDelayed(poll, 2000);
      return;
    }
    approved = "approved".equals(status);
    dialog.setCancelable(true);
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setText(FrameRegion.text("Zamknij", "Close"));
    message.setText(approved ? FrameRegion.text("Telefon połączony", "Phone connected") : "error".equals(status)
        ? FrameRegion.text("Nie udało się potwierdzić połączenia. Spróbuj ponownie.", "Could not confirm connection. Try again.") : FrameRegion.text("Kod wygasł lub połączenie anulowano.", "Code expired or pairing cancelled."));
  }

  private static Bitmap renderQr(JSONArray rows) throws Exception {
    int size = rows.length();
    int scale = 360 / (size + 8);
    int side = scale * (size + 8);
    Bitmap bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.RGB_565);
    bitmap.setDensity(Bitmap.DENSITY_NONE);
    android.graphics.Canvas canvas = new android.graphics.Canvas(bitmap);
    canvas.drawColor(Color.WHITE);
    android.graphics.Paint ink = new android.graphics.Paint();
    canvas.scale(scale, scale);
    for (int y = 0; y < size; y++) {
      String row = rows.getString(y);
      for (int x = 0; x < size; x++) {
        if (row.charAt(x) == '1') canvas.drawRect(x + 4, y + 4, x + 5, y + 5, ink);
      }
    }
    return bitmap;
  }
}
