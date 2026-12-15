package app.smartramka;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

final class LocalPhotoLoader {
  private static final String TAG = MainActivity.TAG;

  private LocalPhotoLoader() {}

  static Bitmap decodeAsset(LocalStore store, String assetId, File legacyCacheDir, boolean legacyFallback) {
    if (!FrameModels.validAssetId(assetId)) return null;
    File file;
    if (legacyFallback) {
      if (legacyCacheDir == null) return null;
      file = new File(legacyCacheDir, assetId + ".bin");
    } else {
      if (store == null) return null;
      file = store.asset(assetId);
    }
    if (file == null || !file.isFile() || file.length() == 0L) return null;
    return decodeFile(file);
  }

  static List<String> listLegacyPhotoIds(File legacyCacheDir) {
    List<String> ids = new ArrayList<>();
    if (legacyCacheDir == null || !legacyCacheDir.isDirectory()) return ids;
    File[] files = legacyCacheDir.listFiles();
    if (files == null) return ids;
    for (File file : files) {
      if (!file.isFile() || file.length() == 0L) continue;
      String name = file.getName();
      if (!name.endsWith(".bin")) continue;
      String id = name.substring(0, name.length() - 4);
      if (FrameModels.validAssetId(id)) ids.add(id);
    }
    return ids;
  }

  static Bitmap decodeFile(File file) {
    try {
      BitmapFactory.Options bounds = new BitmapFactory.Options();
      bounds.inJustDecodeBounds = true;
      BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
      if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
      int sample = 1;
      while (bounds.outWidth / (sample * 2) >= 1280 && bounds.outHeight / (sample * 2) >= 800) {
        sample *= 2;
      }
      BitmapFactory.Options opts = new BitmapFactory.Options();
      opts.inSampleSize = sample;
      opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
      return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
    } catch (Throwable t) {
      Log.w(TAG, "decodePhoto failed: " + t.getMessage());
      return null;
    }
  }

  static Bitmap decodeDataUrlBitmap(String dataUrl) {
    if (!DrawingLimits.acceptsUrl(dataUrl)) return null;
    try {
      byte[] bytes = Base64.decode(dataUrl.substring(DrawingLimits.PREFIX.length()), Base64.NO_WRAP);
      if (!DrawingLimits.acceptsPng(bytes)) return null;
      BitmapFactory.Options opts = new BitmapFactory.Options();
      opts.inJustDecodeBounds = true;
      BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
      if (!"image/png".equals(opts.outMimeType) || !DrawingLimits.acceptsSize(opts.outWidth, opts.outHeight)) return null;
      opts.inJustDecodeBounds = false;
      opts.inScaled = false;
      opts.inSampleSize = 1;
      while (Math.max(opts.outWidth, opts.outHeight) / opts.inSampleSize > 480) opts.inSampleSize *= 2;
      return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
    } catch (RuntimeException | OutOfMemoryError e) {
      return null;
    }
  }

  static String encodeBitmapDataUrl(Bitmap bmp) {
    ByteArrayOutputStream baos = new ByteArrayOutputStream(16 * 1024);
    if (!bmp.compress(Bitmap.CompressFormat.PNG, 92, baos)) return null;
    return DrawingLimits.PREFIX + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
  }
}
