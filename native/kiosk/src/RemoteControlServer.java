package app.smartramka;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;

/**
 * Lightweight LAN-only HTTP bridge on port 8765 for remote observation,
 * real Choreographer FPS telemetry, screenshots, touch injection, and live APK install.
 */
final class RemoteControlServer {
  static final int PORT = 8765;
  private static final String TAG = MainActivity.TAG;

  private final MainActivity activity;
  private final Handler ui = new Handler(Looper.getMainLooper());
  private final ExecutorService pool = Executors.newFixedThreadPool(4);
  private final long startedAtMs = SystemClock.elapsedRealtime();

  private volatile boolean running;
  private ServerSocket serverSocket;
  private Thread acceptThread;

  RemoteControlServer(MainActivity activity) {
    this.activity = activity;
  }

  void start() {
    if (running) return;
    running = true;
    acceptThread = new Thread(this::acceptLoop, "RemoteControlAccept");
    acceptThread.setDaemon(true);
    acceptThread.start();
  }

  void stop() {
    running = false;
    try {
      if (serverSocket != null) serverSocket.close();
    } catch (IOException ignored) {}
    pool.shutdownNow();
  }

  static String localLanIp() {
    try {
      for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
        if (!nif.isUp() || nif.isLoopback()) continue;
        for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
          String host = addr.getHostAddress();
          if (host != null && !host.contains(":") && isPrivateIp(addr)) {
            return host;
          }
        }
      }
    } catch (Exception ignored) {}
    return "0.0.0.0";
  }

  private static boolean isPrivateIp(InetAddress addr) {
    if (addr == null) return false;
    return addr.isLoopbackAddress() || addr.isSiteLocalAddress() || addr.isLinkLocalAddress();
  }

  private void acceptLoop() {
    try {
      serverSocket = new ServerSocket(PORT);
      Log.i(TAG, "RemoteControlServer listening on " + localLanIp() + ":" + PORT);
      while (running) {
        Socket client = serverSocket.accept();
        pool.execute(() -> handleClient(client));
      }
    } catch (IOException e) {
      if (running) Log.w(TAG, "RemoteControlServer accept stopped: " + e.getMessage());
    }
  }

  private void handleClient(Socket socket) {
    try (Socket s = socket) {
      s.setSoTimeout(10_000);
      if (!isPrivateIp(s.getInetAddress())) {
        writeResponse(s.getOutputStream(), 403, "text/plain", "LAN only".getBytes(StandardCharsets.UTF_8));
        return;
      }

      InputStream in = new BufferedInputStream(s.getInputStream());
      String requestLine = readLine(in);
      if (requestLine == null || requestLine.isEmpty()) return;

      String[] parts = requestLine.split(" ");
      if (parts.length < 2) return;
      String method = parts[0];
      String rawTarget = parts[1];

      int contentLength = 0;
      String line;
      while ((line = readLine(in)) != null && !line.isEmpty()) {
        int colon = line.indexOf(':');
        if (colon > 0) {
          String name = line.substring(0, colon).trim().toLowerCase();
          if ("content-length".equals(name)) {
            try { contentLength = Integer.parseInt(line.substring(colon + 1).trim()); } catch (NumberFormatException ignored) {}
          }
        }
      }

      byte[] bodyBytes = new byte[0];
      if (contentLength > 0 && contentLength <= 256 * 1024) {
        bodyBytes = new byte[contentLength];
        int read = 0;
        while (read < contentLength) {
          int n = in.read(bodyBytes, read, contentLength - read);
          if (n < 0) break;
          read += n;
        }
      }
      String body = new String(bodyBytes, StandardCharsets.UTF_8);

      String path = rawTarget;
      Map<String, String> query = new HashMap<>();
      int q = rawTarget.indexOf('?');
      if (q >= 0) {
        path = rawTarget.substring(0, q);
        parseQuery(rawTarget.substring(q + 1), query);
      }

      OutputStream out = s.getOutputStream();
      route(method, path, query, body, out);
    } catch (Exception e) {
      Log.w(TAG, "RemoteControlServer client error: " + e.getMessage());
    }
  }

  private void route(String method, String path, Map<String, String> query, String body, OutputStream out) throws Exception {
    if ("GET".equals(method) && "/health".equals(path)) {
      writeJson(out, 200, buildHealthJson());
      return;
    }

    if ("GET".equals(method) && "/screenshot".equals(path)) {
      float scale = parseFloat(query.get("scale"), 1.0f);
      if (scale <= 0.1f || scale > 1.0f) scale = 1.0f;
      byte[] png = captureScreenshotPng(scale);
      if (png == null) writeJson(out, 500, "{\"ok\":false,\"error\":\"capture_failed\"}");
      else writeResponse(out, 200, "image/png", png);
      return;
    }

    if ("POST".equals(method) && "/tap".equals(path)) {
      float x = parseFloat(query.get("x"), -1f);
      float y = parseFloat(query.get("y"), -1f);
      if (x < 0 || y < 0) {
        writeJson(out, 400, "{\"ok\":false,\"error\":\"missing_xy\"}");
        return;
      }
      injectTap(x, y);
      writeJson(out, 200, "{\"ok\":true}");
      return;
    }

    if ("POST".equals(method) && "/drag".equals(path)) {
      float x1 = parseFloat(query.get("x1"), -1f);
      float y1 = parseFloat(query.get("y1"), -1f);
      float x2 = parseFloat(query.get("x2"), -1f);
      float y2 = parseFloat(query.get("y2"), -1f);
      int steps = Math.max(2, Math.min(80, (int) parseFloat(query.get("steps"), 18f)));
      int durationMs = Math.max(40, Math.min(2000, (int) parseFloat(query.get("ms"), 240f)));
      if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) {
        writeJson(out, 400, "{\"ok\":false,\"error\":\"missing_coords\"}");
        return;
      }
      injectDrag(x1, y1, x2, y2, steps, durationMs);
      writeJson(out, 200, "{\"ok\":true}");
      return;
    }

    if ("POST".equals(method) && "/debug".equals(path)) {
      boolean reset = "1".equals(query.get("reset"));
      Boolean day = parseBoolOpt(query.get("day"));
      Boolean morning = parseBoolOpt(query.get("morning"));
      Boolean winter = parseBoolOpt(query.get("winter"));
      Boolean center = parseBoolOpt(query.get("center"));
      Boolean perf = parseBoolOpt(query.get("perf"));
      ui.post(() -> activity.remoteDebug(reset, day, morning, winter, center, perf));
      writeJson(out, 200, "{\"ok\":true}");
      return;
    }

    if ("POST".equals(method) && "/reload".equals(path)) {
      ui.post(activity::remoteReload);
      writeJson(out, 200, "{\"ok\":true}");
      return;
    }

    if ("POST".equals(method) && "/install-apk".equals(path)) {
      String url = query.get("url");
      if (url == null || url.isEmpty()) url = body.trim();
      if (!DeviceAccess.allows(url)) {
        writeJson(out, 400, "{\"ok\":false,\"error\":\"url_not_allowed\"}");
        return;
      }
      final String target = url;
      ui.post(() -> LiveApkUpdater.downloadAndInstall(activity, target));
      writeJson(out, 200, "{\"ok\":true}");
      return;
    }

    writeJson(out, 404, "{\"ok\":false,\"error\":\"not_found\"}");
  }

  private String buildHealthJson() throws Exception {
    JSONObject o = new JSONObject();
    o.put("ok", true);
    o.put("mode", "native-v3");
    o.put("ip", localLanIp());
    o.put("port", PORT);
    o.put("uptimeMs", SystemClock.elapsedRealtime() - startedAtMs);
    try {
      android.content.pm.PackageInfo pi = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0);
      o.put("versionCode", pi.versionCode);
      o.put("versionName", pi.versionName);
    } catch (Exception ignored) {}

    Runtime rt = Runtime.getRuntime();
    o.put("javaHeapUsedMb", Math.round((rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0)));
    o.put("javaHeapMaxMb", Math.round(rt.maxMemory() / (1024.0 * 1024.0)));
    Debug.MemoryInfo mi = new Debug.MemoryInfo();
    Debug.getMemoryInfo(mi);
    o.put("totalPssKb", mi.getTotalPss());

    CountDownLatch latch = new CountDownLatch(1);
    ui.post(() -> {
      try {
        View decor = activity.getWindow().getDecorView();
        o.put("screenWidth", decor.getWidth());
        o.put("screenHeight", decor.getHeight());
        StandByView view = activity.standByView();
        if (view != null) {
          view.appendFrameStats(o);
          o.put("fps", view.getMeasuredFps());
          o.put("avgMs", Math.round(view.getMeasuredAvgMs() * 10.0) / 10.0);
          o.put("p95Ms", Math.round(view.getMeasuredP95Ms() * 10.0) / 10.0);
        }
      } catch (Exception ignored) {} finally {
        latch.countDown();
      }
    });
    latch.await(3, TimeUnit.SECONDS);
    return o.toString();
  }

  private byte[] captureScreenshotPng(float scale) throws InterruptedException {
    AtomicReference<Bitmap> ref = new AtomicReference<>();
    CountDownLatch latch = new CountDownLatch(1);
    ui.post(() -> {
      try {
        View decor = activity.getWindow().getDecorView();
        int w = decor.getWidth();
        int h = decor.getHeight();
        if (w > 0 && h > 0) {
          int outW = Math.max(1, Math.round(w * scale));
          int outH = Math.max(1, Math.round(h * scale));
          Bitmap bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
          Canvas canvas = new Canvas(bmp);
          if (scale != 1.0f) canvas.scale(scale, scale);
          decor.draw(canvas);
          ref.set(bmp);
        }
      } catch (Throwable t) {
        Log.w(TAG, "Screenshot failed", t);
      } finally {
        latch.countDown();
      }
    });
    latch.await(5, TimeUnit.SECONDS);
    Bitmap bmp = ref.get();
    if (bmp == null) return null;
    try {
      ByteArrayOutputStream baos = new ByteArrayOutputStream(64 * 1024);
      bmp.compress(Bitmap.CompressFormat.PNG, 90, baos);
      return baos.toByteArray();
    } finally {
      bmp.recycle();
    }
  }

  private void injectTap(float x, float y) throws InterruptedException {
    long downTime = SystemClock.uptimeMillis();
    dispatchTouchSync(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0));
    Thread.sleep(40);
    dispatchTouchSync(MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0));
  }

  private void injectDrag(float x1, float y1, float x2, float y2, int steps, int durationMs) throws InterruptedException {
    long downTime = SystemClock.uptimeMillis();
    dispatchTouchSync(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x1, y1, 0));
    long stepDelay = Math.max(8, durationMs / steps);
    for (int i = 1; i <= steps; i++) {
      Thread.sleep(stepDelay);
      float t = (float) i / steps;
      float cx = x1 + (x2 - x1) * t;
      float cy = y1 + (y2 - y1) * t;
      dispatchTouchSync(MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, cx, cy, 0));
    }
    Thread.sleep(16);
    dispatchTouchSync(MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x2, y2, 0));
  }

  private void dispatchTouchSync(MotionEvent ev) throws InterruptedException {
    CountDownLatch latch = new CountDownLatch(1);
    ui.post(() -> {
      try {
        activity.dispatchTouchEvent(ev);
      } finally {
        ev.recycle();
        latch.countDown();
      }
    });
    latch.await(2, TimeUnit.SECONDS);
  }

  private static void writeJson(OutputStream out, int code, String json) throws IOException {
    writeResponse(out, code, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8));
  }

  private static void writeResponse(OutputStream out, int code, String contentType, byte[] body) throws IOException {
    String status = code == 200 ? "OK" : code == 400 ? "Bad Request" : code == 403 ? "Forbidden" : code == 404 ? "Not Found" : "Error";
    String header = "HTTP/1.1 " + code + " " + status + "\r\n"
        + "Content-Type: " + contentType + "\r\n"
        + "Content-Length: " + body.length + "\r\n"
        + "Connection: close\r\n\r\n";
    out.write(header.getBytes(StandardCharsets.US_ASCII));
    out.write(body);
    out.flush();
  }

  private static String readLine(InputStream in) throws IOException {
    ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
    int b;
    while ((b = in.read()) != -1) {
      if (b == '\n') break;
      if (b != '\r') buf.write(b);
    }
    if (b == -1 && buf.size() == 0) return null;
    return buf.toString("UTF-8");
  }

  private static void parseQuery(String qs, Map<String, String> out) {
    for (String pair : qs.split("&")) {
      if (pair.isEmpty()) continue;
      int eq = pair.indexOf('=');
      try {
        if (eq > 0) {
          out.put(URLDecoder.decode(pair.substring(0, eq), "UTF-8"),
              URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
        } else {
          out.put(URLDecoder.decode(pair, "UTF-8"), "");
        }
      } catch (Exception ignored) {}
    }
  }

  private static float parseFloat(String raw, float fallback) {
    if (raw == null || raw.isEmpty()) return fallback;
    try { return Float.parseFloat(raw); } catch (NumberFormatException e) { return fallback; }
  }

  private static Boolean parseBoolOpt(String raw) {
    if ("1".equals(raw) || "true".equalsIgnoreCase(raw)) return Boolean.TRUE;
    if ("0".equals(raw) || "false".equalsIgnoreCase(raw)) return Boolean.FALSE;
    return null;
  }
}
