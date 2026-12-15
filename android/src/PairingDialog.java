package app.smartramka;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

final class PairingDialog {
  private final AlertDialog dialog;
  private final LocalPanelServer server;
  private final Handler handler;
  private final ImageView qr;
  private final TextView message;
  private final PanelAuth.PairingListener listener;
  private final Runnable expireCheck;
  private String pairingId;
  private String lanAddress;
  private Bitmap qrBitmap;
  private boolean approved;
  private boolean dismissed;

  PairingDialog(Activity activity, LocalPanelServer server, Handler handler) {
    this.server = server;
    this.handler = handler;

    LinearLayout body = new LinearLayout(activity);
    body.setOrientation(LinearLayout.VERTICAL);
    body.setGravity(Gravity.CENTER);
    body.setPadding(32, 20, 32, 16);

    qr = new ImageView(activity);
    qr.setScaleType(ImageView.ScaleType.CENTER);
    qr.setVisibility(View.GONE);
    body.addView(qr, 360, 360);

    message = new TextView(activity);
    message.setTextSize(22);
    message.setTextColor(Color.WHITE);
    message.setPadding(0, 20, 0, 0);
    message.setGravity(Gravity.CENTER);
    message.setText(FrameRegion.text("Przygotowuję kod QR…", "Preparing QR code…"));
    body.addView(message);

    AlertDialog.Builder builder = new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle(FrameRegion.text("Połącz telefon", "Connect phone"))
        .setView(body)
        .setPositiveButton(FrameRegion.text("Kody są zgodne", "Codes match"), null)
        .setNegativeButton(FrameRegion.text("Anuluj", "Cancel"), null);

    if (server.activeSessionCount() > 0) {
      builder.setNeutralButton(FrameRegion.text("Odłącz telefony", "Disconnect phones"), (d, which) -> {
        server.revokeAllSessions();
      });
    }

    dialog = builder.create();
    this.expireCheck = () -> {
      if (dismissed || !dialog.isShowing() || pairingId == null) return;
      PanelAuth.PairingSnapshot snap = server.pairingSnapshot(pairingId);
      update(snap.status, snap.comparisonCode);
    };
    this.listener = snapshot -> handler.post(() -> {
      if (dismissed || !dialog.isShowing()) return;
      if (pairingId != null && !pairingId.equals(snapshot.id)) return;
      update(snapshot.status, snapshot.comparisonCode);
    });
    dialog.setOnDismissListener(d -> {
      dismissed = true;
      handler.removeCallbacks(expireCheck);
      server.clearPairingListener(listener);
      qr.setImageDrawable(null);
      if (qrBitmap != null) {
        qrBitmap.recycle();
        qrBitmap = null;
      }
      if (pairingId != null && !approved) {
        server.revokePairing(pairingId);
      }
    });
  }

  void show() {
    FrameDialog.show(dialog, false);
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setVisibility(View.GONE);
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
      if (pairingId == null) return;
      handler.removeCallbacks(expireCheck);
      dialog.setCancelable(false);
      dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
      v.setVisibility(View.GONE);
      message.setText(FrameRegion.text("Łączenie…", "Connecting…"));
      boolean ok = server.approvePairing(pairingId);
      update(ok ? "approved" : "expired", null);
    });

    LocalPanelServer.PairingStart started = server.startPairingSession(listener);
    if (started == null) {
      update("wifi_required", null);
      return;
    }
    pairingId = started.id;
    lanAddress = started.displayHost;
    try {
      qrBitmap = renderQr(QrCodeMatrix.encode(started.setupUrl));
      qr.setImageBitmap(qrBitmap);
      update("pending", null);
      long delay = Math.max(1000L, started.expiresAt - System.currentTimeMillis() + 250L);
      handler.postDelayed(expireCheck, delay);
    } catch (Exception e) {
      server.revokePairing(pairingId);
      pairingId = null;
      update("error", null);
    }
  }

  void dismiss() {
    dismissed = true;
    handler.removeCallbacks(expireCheck);
    server.clearPairingListener(listener);
    if (dialog.isShowing()) {
      dialog.dismiss();
    }
  }

  private void update(String status, String code) {
    qr.setVisibility("pending".equals(status) ? View.VISIBLE : View.GONE);
    boolean claimed = "claimed".equals(status) && code != null && code.matches("[0-9]{6}");
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setVisibility(claimed ? View.VISIBLE : View.GONE);
    if ("pending".equals(status)) {
      String hostLine = lanAddress != null ? "\n" + lanAddress : "";
      message.setText(FrameRegion.text(
          "Zeskanuj kod aparatem telefonu\nTa sama sieć Wi-Fi" + hostLine,
          "Scan the code with your phone\nSame Wi-Fi network" + hostLine));
      return;
    }
    if (claimed) {
      message.setText(FrameRegion.text("Porównaj kod z telefonem\n", "Compare with your phone\n") + code);
      return;
    }
    approved = "approved".equals(status);
    handler.removeCallbacks(expireCheck);
    dialog.setCancelable(true);
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setText(FrameRegion.text("Zamknij", "Close"));
    if (approved) {
      message.setText(FrameRegion.text("Telefon połączony", "Phone connected"));
    } else if ("wifi_required".equals(status)) {
      message.setText(FrameRegion.text(
          "Połącz ramkę z prywatną siecią Wi-Fi i spróbuj ponownie.",
          "Connect the frame to a private Wi-Fi network and try again."));
    } else if ("error".equals(status)) {
      message.setText(FrameRegion.text(
          "Nie udało się przygotować kodu QR. Spróbuj ponownie.",
          "Could not prepare the QR code. Try again."));
    } else {
      message.setText(FrameRegion.text(
          "Kod wygasł lub połączenie anulowano.",
          "Code expired or pairing cancelled."));
    }
  }

  private static Bitmap renderQr(boolean[][] matrix) {
    int size = matrix.length;
    int quiet = 4;
    int scale = Math.max(1, 360 / (size + quiet * 2));
    int side = scale * (size + quiet * 2);
    Bitmap bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.RGB_565);
    bitmap.setDensity(Bitmap.DENSITY_NONE);
    Canvas canvas = new Canvas(bitmap);
    canvas.drawColor(Color.WHITE);
    Paint ink = new Paint();
    ink.setColor(Color.BLACK);
    canvas.scale(scale, scale);
    for (int y = 0; y < size; y++) {
      boolean[] row = matrix[y];
      for (int x = 0; x < row.length; x++) {
        if (row[x]) canvas.drawRect(x + quiet, y + quiet, x + quiet + 1, y + quiet + 1, ink);
      }
    }
    return bitmap;
  }
}
