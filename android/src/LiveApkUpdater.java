package app.smartramka;

import android.app.Activity;
import android.app.ProgressDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

final class LiveApkUpdater {
  private static final String TAG = MainActivity.TAG;

  @SuppressWarnings("deprecation")
  static void downloadAndInstall(Activity activity, String apkUrl) {
    if (!DeviceAccess.allows(apkUrl)) {
      Toast.makeText(activity, FrameRegion.text("Niedozwolony adres APK", "APK address not allowed"), Toast.LENGTH_SHORT).show();
      return;
    }
    Handler ui = new Handler(Looper.getMainLooper());
    ProgressDialog progress = new ProgressDialog(activity, android.R.style.Theme_Material_Dialog_Alert);
    progress.setTitle(FrameRegion.text("Aktualizacja Smart Ramki", "Smart Ramka update"));
    progress.setMessage(FrameRegion.text("Pobieranie nowej wersji…", "Downloading update…"));
    progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
    progress.setIndeterminate(true);
    progress.setCancelable(false);
    progress.show();

    new Thread(() -> {
      HttpURLConnection conn = null;
      try {
        File dir = activity.getExternalCacheDir();
        if (dir == null) dir = activity.getCacheDir();
        File outFile = new File(dir, "smart-ramka-update.apk");
        if (outFile.exists()) outFile.delete();

        conn = (HttpURLConnection) new URL(apkUrl).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(30_000);
        conn.connect();
        int code = conn.getResponseCode();
        if (code != 200) throw new Exception("HTTP " + code);

        int total = conn.getContentLength();
        if (total > 0) {
          ui.post(() -> {
            progress.setIndeterminate(false);
            progress.setMax(100);
          });
        }

        try (InputStream in = conn.getInputStream(); FileOutputStream out = new FileOutputStream(outFile)) {
          byte[] buf = new byte[16 * 1024];
          int n;
          long downloaded = 0;
          while ((n = in.read(buf)) >= 0) {
            out.write(buf, 0, n);
            downloaded += n;
            if (total > 0) {
              final int pct = (int) Math.min(100, (downloaded * 100L) / total);
              ui.post(() -> progress.setProgress(pct));
            }
          }
        }
        outFile.setReadable(true, false);

        ui.post(() -> {
          progress.dismiss();
          Intent install = new Intent(Intent.ACTION_VIEW);
          install.setDataAndType(Uri.fromFile(outFile), "application/vnd.android.package-archive");
          install.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
          activity.startActivity(install);
        });
      } catch (Exception e) {
        Log.w(TAG, "LiveApkUpdater failed: " + e.getMessage());
        ui.post(() -> {
          progress.dismiss();
          Toast.makeText(activity, FrameRegion.text("Błąd aktualizacji: ", "Update failed: ") + e.getMessage(), Toast.LENGTH_LONG).show();
        });
      } finally {
        if (conn != null) conn.disconnect();
      }
    }, "LiveApkUpdater").start();
  }
}
