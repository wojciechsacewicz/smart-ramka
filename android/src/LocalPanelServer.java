package app.smartramka;

import android.app.Activity;
import android.content.Context;
import android.content.res.AssetManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.lang.ref.WeakReference;
import javax.net.ssl.HttpsURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class LocalPanelServer {
  static final int DEFAULT_PORT = 8480;
  static final int MAX_SMALL_JSON_BYTES = 16 * 1024;
  static final int MAX_JSON_BODY_BYTES = LocalSettingsSchema.MAX_SETTINGS_BYTES + MAX_SMALL_JSON_BYTES;
  private static final int NORMAL_SO_TIMEOUT_MS = 15_000;
  private static final int STREAM_SO_TIMEOUT_MS = 120_000;
  private static final int LOCATION_MAX_BYTES = 32 * 1024;
  private static final String TAG = "LocalPanelServer";
  private static final String PANEL_CSP =
      "default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; "
          + "connect-src 'self'; img-src 'self' blob:; form-action 'none'; base-uri 'none'; frame-ancestors 'none'";

  interface AssetSource {
    byte[] load(String relativePath) throws IOException;
  }

  interface NetworkEnv {
    String resolvePrivateWifiIp();
    boolean isAllowedClient(InetAddress peer, InetAddress local);
  }

  interface FramePrompter {
    boolean promptBackup(PanelAuth.BackupActionView action, Runnable onApprove, Runnable onDeny);
    void dismissBackupPrompt();
  }

  interface LocationLookup {
    JSONArray search(String query, String lang) throws Exception;
  }

  static final class PairingStart {
    final String id;
    final String setupUrl;
    final String displayHost;
    final long expiresAt;

    PairingStart(String id, String setupUrl, String displayHost, long expiresAt) {
      this.id = id;
      this.setupUrl = setupUrl;
      this.displayHost = displayHost;
      this.expiresAt = expiresAt;
    }
  }

  private final LocalStore store;
  private final Runnable onChanged;
  private final PanelAuth auth;
  private final AssetSource assets;
  private final NetworkEnv network;
  private final FramePrompter prompter;
  private final LocationLookup locationLookup;
  private final int preferredPort;
  private final boolean bindLoopbackOnly;
  private final AtomicBoolean patchBusy = new AtomicBoolean(false);
  private final AtomicBoolean backupTransferBusy = new AtomicBoolean(false);

  private volatile boolean running;
  private volatile int boundPort = -1;
  private ServerSocket serverSocket;
  private Thread acceptThread;
  private ExecutorService workers;
  private volatile WeakReference<Activity> activeActivity = new WeakReference<Activity>(null);
  private PairingDialog activePairingDialog;
  private BackupConfirmDialog activeBackupDialog;

  public LocalPanelServer(Context context, LocalStore store, Runnable onChanged) {
    if (context == null) throw new IllegalArgumentException("context required");
    if (store == null) throw new IllegalArgumentException("store required");
    this.store = store;
    this.onChanged = onChanged;
    this.auth = new PanelAuth();
    this.preferredPort = DEFAULT_PORT;
    this.bindLoopbackOnly = false;
    final Context appContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
    if (context instanceof Activity) {
      this.activeActivity = new WeakReference<Activity>((Activity) context);
    }
    this.assets = new AndroidAssetSource(appContext.getAssets());
    this.network = new NetworkEnv() {
      @Override public String resolvePrivateWifiIp() {
        return LanNetwork.resolvePrivateWifiIp(appContext);
      }

      @Override public boolean isAllowedClient(InetAddress peer, InetAddress local) {
        String wifiIp = LanNetwork.resolvePrivateWifiIp(appContext);
        if (wifiIp == null) return false;
        return LanNetwork.isAllowedClient(peer, local, wifiIp, false);
      }
    };
    this.prompter = new AndroidFramePrompter();
    this.locationLookup = LocalPanelServer::fetchOpenMeteoLocations;
  }

  LocalPanelServer(LocalStore store, Runnable onChanged, PanelAuth auth, AssetSource assets,
      NetworkEnv network, FramePrompter prompter, LocationLookup locationLookup,
      int preferredPort, boolean bindLoopbackOnly) {
    this.store = store;
    this.onChanged = onChanged;
    this.auth = auth != null ? auth : new PanelAuth();
    this.assets = assets;
    this.network = network;
    this.prompter = prompter;
    this.locationLookup = locationLookup != null ? locationLookup : LocalPanelServer::fetchOpenMeteoLocations;
    this.preferredPort = preferredPort;
    this.bindLoopbackOnly = bindLoopbackOnly;
  }

  public synchronized void start() {
    if (running) return;
    try {
      serverSocket = openServerSocket();
      boundPort = serverSocket.getLocalPort();
    } catch (IOException e) {
      logWarn("Failed to start local panel server");
      return;
    }
    running = true;
    workers = new ThreadPoolExecutor(
        1, 6, 30L, TimeUnit.SECONDS,
        new SynchronousQueue<Runnable>(),
        new DaemonThreadFactory("LocalPanelWorker"));
    acceptThread = new Thread(this::acceptLoop, "LocalPanelAccept");
    acceptThread.setDaemon(true);
    acceptThread.start();
    logInfo("LocalPanelServer listening on port " + boundPort);
  }

  public synchronized void stop() {
    running = false;
    boundPort = -1;
    auth.revokeAll();
    prompter.dismissBackupPrompt();
    dismissPairingDialogSafe();
    if (serverSocket != null) {
      try { serverSocket.close(); } catch (IOException ignored) {}
      serverSocket = null;
    }
    if (workers != null) {
      workers.shutdownNow();
      workers = null;
    }
    if (acceptThread != null) {
      acceptThread.interrupt();
      acceptThread = null;
    }
  }

  public void showPairing(Activity activity) {
    if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
    activeActivity = new WeakReference<Activity>(activity);
    start();
    Handler ui = new Handler(Looper.getMainLooper());
    Runnable show = () -> {
      if (activity.isFinishing() || activity.isDestroyed()) return;
      if (activePairingDialog != null) {
        activePairingDialog.dismiss();
      }
      activePairingDialog = new PairingDialog(activity, this, ui);
      activePairingDialog.show();
    };
    if (Looper.myLooper() == Looper.getMainLooper()) {
      show.run();
    } else {
      ui.post(show);
    }
  }

  public int port() {
    return boundPort;
  }

  public boolean isRunning() {
    return running;
  }

  public int activeSessionCount() {
    return auth.activeApprovedSessionCount();
  }

  public void revokeAllSessions() {
    auth.revokeAll();
    prompter.dismissBackupPrompt();
  }

  PairingStart startPairingSession(PanelAuth.PairingListener listener) {
    if (!running || boundPort <= 0) start();
    if (!running || boundPort <= 0) return null;
    String ip = network.resolvePrivateWifiIp();
    if (ip == null || ip.isEmpty()) return null;
    auth.setPairingListener(listener);
    PanelAuth.PairingCreated created = auth.createPairing();
    String host = ip + ":" + boundPort;
    String setupUrl = "http://" + host + "/#pair=" + created.id + "." + created.secret;
    return new PairingStart(created.id, setupUrl, host, created.expiresAt);
  }

  void clearPairingListener(PanelAuth.PairingListener listener) {
    auth.clearPairingListener(listener);
  }

  PanelAuth.PairingSnapshot pairingSnapshot(String pairingId) {
    return auth.pairingSnapshot(pairingId);
  }

  boolean approvePairing(String pairingId) {
    return auth.approvePairing(pairingId);
  }

  void revokePairing(String pairingId) {
    auth.revokePairing(pairingId);
  }

  private ServerSocket openServerSocket() throws IOException {
    if (bindLoopbackOnly) {
      return new ServerSocket(preferredPort, 16, InetAddress.getByName("127.0.0.1"));
    }
    if (preferredPort > 0 && preferredPort != 8765) {
      try {
        return new ServerSocket(preferredPort, 16);
      } catch (IOException ignored) {
      }
    }
    return new ServerSocket(0, 16);
  }

  private void acceptLoop() {
    while (running) {
      ServerSocket ss = serverSocket;
      if (ss == null || ss.isClosed()) break;
      try {
        Socket client = ss.accept();
        ExecutorService pool = workers;
        if (pool == null || pool.isShutdown()) {
          safeClose(client);
          break;
        }
        try {
          pool.execute(() -> handleClient(client));
        } catch (RejectedExecutionException busy) {
          try {
            PanelHttp.writeJson(client.getOutputStream(), 503, "{\"error\":\"server_busy\"}", null);
          } catch (IOException ignored) {}
          safeClose(client);
        }
      } catch (IOException e) {
        if (running) logWarn("Accept loop interrupted");
      }
    }
  }

  private void handleClient(Socket socket) {
    try (Socket s = socket) {
      s.setSoTimeout(NORMAL_SO_TIMEOUT_MS);
      OutputStream out = s.getOutputStream();
      try {
        if (!network.isAllowedClient(s.getInetAddress(), s.getLocalAddress())) {
          PanelHttp.writeJson(out, 403, "{\"error\":\"lan_only\"}", null);
          return;
        }

        InputStream in = new BufferedInputStream(s.getInputStream(), PanelHttp.STREAM_BUFFER_BYTES);
        PanelHttp.RequestHead req = PanelHttp.parseRequest(in);
        if (req == null) return;

        String expectedHost = s.getLocalAddress().getHostAddress() + ":" + boundPort;
        String expectedOrigin = "http://" + expectedHost;
        String clientIp = s.getInetAddress().getHostAddress();

        PanelHttp.verifyHost(req, expectedHost);
        boolean isSafeMethod = "GET".equals(req.method) || "HEAD".equals(req.method);
        boolean isApi = req.path.startsWith("/api/");
        PanelHttp.verifyOriginAndFetchSite(req, expectedOrigin, !isSafeMethod, !isApi);

        if (!isApi) {
          handleStatic(req, out);
          return;
        }

        auth.checkApiRate(clientIp);
        handleApi(s, req, in, out, clientIp);
      } catch (PanelHttp.HttpException e) {
        PanelHttp.writeJson(out, e.status, errorJson(e.code), null);
      } catch (PanelAuth.AuthException e) {
        PanelHttp.writeJson(out, e.status, errorJson(e.code), null);
      } catch (Exception e) {
        if (e instanceof LocalStore.Conflict) {
          PanelHttp.writeJson(out, 409, errorJson("settings_conflict"), null);
        } else if (e instanceof EOFException) {
          PanelHttp.writeJson(out, 400, errorJson("truncated_body"), null);
        } else if (e instanceof LocalStore.ValidationException
            && "body_too_large".equals(((LocalStore.ValidationException) e).code)) {
          PanelHttp.writeJson(out, 413, errorJson("body_too_large"), null);
        } else if (e instanceof ZipException) {
          PanelHttp.writeJson(out, 422, errorJson("invalid_backup"), null);
        } else if (e instanceof JSONException || e instanceof IllegalArgumentException) {
          PanelHttp.writeJson(out, 422, errorJson("invalid_input"), null);
        } else if (e instanceof LocalStore.CapacityException
            || (e instanceof IOException && isStorageFullError((IOException) e))) {
          PanelHttp.writeJson(out, 507, errorJson("storage_full"), null);
        } else {
          PanelHttp.writeJson(out, 500, errorJson("server_error"), null);
        }
      }
      try { s.shutdownOutput(); } catch (IOException ignored) {}
    } catch (IOException ignored) {
    }
  }

  private void handleStatic(PanelHttp.RequestHead req, OutputStream out) throws Exception {
    if (!"GET".equals(req.method) && !"HEAD".equals(req.method)) {
      throw new PanelHttp.HttpException(405, "method_not_allowed");
    }
    boolean headOnly = "HEAD".equals(req.method);
    String path = req.path;
    if ("/".equals(path) || "/index.html".equals(path)) {
      byte[] raw = assets.load("index.html");
      if (raw == null) throw new PanelHttp.HttpException(404, "not_found");
      String html = applyPreferredLanguage(new String(raw, StandardCharsets.UTF_8), req);
      PanelHttp.writeStatic(out, 200, "text/html; charset=utf-8",
          html.getBytes(StandardCharsets.UTF_8), headOnly, PANEL_CSP, false);
      return;
    }
    if (path.startsWith("/assets/") || path.startsWith("/fonts/")) {
      String rel = sanitizeAssetPath(path.substring(1));
      if (rel == null) throw new PanelHttp.HttpException(404, "not_found");
      byte[] data = assets.load(rel);
      if (data == null) throw new PanelHttp.HttpException(404, "not_found");
      PanelHttp.writeStatic(out, 200, contentTypeFor(rel), data, headOnly, null, true);
      return;
    }
    throw new PanelHttp.HttpException(404, "not_found");
  }

  private void handleApi(Socket socket, PanelHttp.RequestHead req, InputStream in, OutputStream out,
      String clientIp) throws Exception {
    String method = req.method;
    String path = req.path;

    if ("/api/pair/claim".equals(path)) {
      if (!"POST".equals(method)) throw new PanelHttp.HttpException(405, "method_not_allowed");
      requireJsonMediaType(req);
      JSONObject body = parseJsonBody(in, req, MAX_SMALL_JSON_BYTES);
      PanelAuth.ClaimResult claimed = auth.claimPairing(body.optString("id", ""), body.optString("secret", ""), clientIp);
      JSONObject resp = new JSONObject();
      resp.put("status", "pending");
      resp.put("comparisonCode", claimed.comparisonCode);
      resp.put("expiresAt", PanelAuth.formatIsoUtc(claimed.expiresAt));
      resp.put("csrfToken", claimed.csrfToken);
      Map<String, String> headers = Collections.singletonMap("Set-Cookie",
          PanelHttp.sessionCookieHeader(claimed.sessionToken, (int) (PanelAuth.SESSION_TTL_MS / 1000L)));
      PanelHttp.writeJson(out, 200, resp.toString(), headers);
      return;
    }

    if ("/api/pair/session".equals(path)) {
      if (!"GET".equals(method)) throw new PanelHttp.HttpException(405, "method_not_allowed");
      PanelAuth.SessionView session = auth.requireSession(req.cookie(PanelAuth.SESSION_COOKIE), false);
      JSONObject resp = new JSONObject();
      resp.put("status", session.approved ? "approved" : "pending");
      resp.put("comparisonCode", session.comparisonCode);
      resp.put("expiresAt", PanelAuth.formatIsoUtc(session.expiresAt));
      PanelHttp.writeJson(out, 200, resp.toString(), null);
      return;
    }

    if ("/api/pair/done".equals(path)) {
      if (!"POST".equals(method)) throw new PanelHttp.HttpException(405, "method_not_allowed");
      requireJsonMediaType(req);
      PanelAuth.SessionView session = auth.requireSession(req.cookie(PanelAuth.SESSION_COOKIE), false);
      auth.requireCsrf(session, req.header("x-ramka-csrf"));
      readDiscardJson(in, req);
      auth.revokeSession(session);
      prompter.dismissBackupPrompt();
      Map<String, String> headers = Collections.singletonMap("Set-Cookie",
          PanelHttp.sessionCookieHeader("", 0));
      PanelHttp.writeJson(out, 200, "{\"ok\":true}", headers);
      return;
    }

    PanelAuth.SessionView session = auth.requireSession(req.cookie(PanelAuth.SESSION_COOKIE), true);
    boolean isUnsafe = !("GET".equals(method) || "HEAD".equals(method));
    if (isUnsafe) {
      auth.requireCsrf(session, req.header("x-ramka-csrf"));
    }

    if ("/api/settings".equals(path)) {
      if ("GET".equals(method)) {
        JSONObject data = buildSettingsResponse(store.settings(), session);
        PanelHttp.writeJson(out, 200, data.toString(), null);
        return;
      }
      if ("PATCH".equals(method)) {
        requireJsonMediaType(req);
        if (!patchBusy.compareAndSet(false, true)) throw new PanelHttp.HttpException(409, "settings_busy");
        try {
          JSONObject patch = parseJsonBody(in, req, MAX_JSON_BODY_BYTES);
          JSONObject display = patch.optJSONObject("display");
          JSONObject saver = display == null ? null : display.optJSONObject("screensaver");
          JSONObject note = saver == null ? null : saver.optJSONObject("note");
          if (note != null && note.has("drawing")) {
            android.graphics.Bitmap drawing = LocalPhotoLoader.decodeDataUrlBitmap(note.optString("drawing", ""));
            if (drawing == null) throw new PanelHttp.HttpException(422, "invalid_drawing");
            drawing.recycle();
          }
          JSONObject updated = store.patch(patch);
          notifyChanged();
          JSONObject data = buildSettingsResponse(updated != null ? updated : store.settings(), session);
          PanelHttp.writeJson(out, 200, data.toString(), null);
        } finally {
          patchBusy.set(false);
        }
        return;
      }
      throw new PanelHttp.HttpException(405, "method_not_allowed");
    }

    if ("/api/capacity".equals(path)) {
      if (!"GET".equals(method)) throw new PanelHttp.HttpException(405, "method_not_allowed");
      JSONObject cap = store.capacity();
      PanelHttp.writeJson(out, 200, (cap != null ? cap : new JSONObject()).toString(), null);
      return;
    }

    if ("/api/settings/locations".equals(path)) {
      if (!"GET".equals(method)) throw new PanelHttp.HttpException(405, "method_not_allowed");
      String q = req.query.get("q");
      if (q == null || q.trim().length() < 2 || q.trim().length() > 80) {
        throw new PanelHttp.HttpException(422, "invalid_location_query");
      }
      String lang = "en".equals(req.query.get("lang")) ? "en" : "pl";
      JSONArray locations;
      try {
        locations = locationLookup.search(q.trim(), lang);
      } catch (Exception e) {
        throw new PanelHttp.HttpException(502, "upstream_unavailable");
      }
      JSONObject resp = new JSONObject();
      resp.put("locations", locations != null ? locations : new JSONArray());
      PanelHttp.writeJson(out, 200, resp.toString(), null);
      return;
    }

    if ("/api/settings/background".equals(path)) {
      if (!"POST".equals(method)) throw new PanelHttp.HttpException(405, "method_not_allowed");
      if (!"image/jpeg".equals(PanelHttp.mediaType(req))) {
        throw new PanelHttp.HttpException(415, "jpeg_required");
      }
      byte[] jpeg = PanelHttp.readBoundedBody(in, req, LocalJpeg.MAX_ASSET_BYTES);
      PanelHttp.validateJpeg(jpeg);
      String assetId = store.upload(jpeg);
      JSONObject resp = new JSONObject();
      resp.put("assetId", assetId);
      PanelHttp.writeJson(out, 201, resp.toString(), null);
      return;
    }

    if (path.startsWith("/api/settings/background/")) {
      if (!"GET".equals(method) && !"HEAD".equals(method)) {
        throw new PanelHttp.HttpException(405, "method_not_allowed");
      }
      String id = path.substring("/api/settings/background/".length());
      if (!isSafeAssetId(id)) {
        throw new PanelHttp.HttpException(404, "not_found");
      }
      File file = store.asset(id);
      if (file == null || !file.isFile()) {
        throw new PanelHttp.HttpException(404, "not_found");
      }
      PanelHttp.writeFileStream(out, "image/jpeg", file, "HEAD".equals(method));
      return;
    }

    if ("/api/backup/export/request".equals(path)) {
      if (!"POST".equals(method)) throw new PanelHttp.HttpException(405, "method_not_allowed");
      requireJsonMediaType(req);
      readDiscardJson(in, req);
      PanelAuth.BackupActionView action = auth.requestBackup(session, PanelAuth.BackupKind.EXPORT, "backup.zip", 0L);
      boolean prompted = prompter.promptBackup(action,
          () -> auth.approveBackup(action.id),
          () -> auth.denyBackup(action.id));
      if (!prompted) {
        auth.denyBackup(action.id);
        throw new PanelHttp.HttpException(503, "frame_unavailable");
      }
      PanelHttp.writeJson(out, 202, backupActionJson(action).toString(), null);
      return;
    }

    if ("/api/backup/restore/request".equals(path)) {
      if (!"POST".equals(method)) throw new PanelHttp.HttpException(405, "method_not_allowed");
      requireJsonMediaType(req);
      JSONObject body = parseJsonBody(in, req, MAX_SMALL_JSON_BYTES);
      Object rawSize = body.opt("size");
      long size = rawSize instanceof Integer || rawSize instanceof Long ? ((Number) rawSize).longValue() : -1L;
      if (size <= 0L) {
        throw new PanelHttp.HttpException(422, "invalid_backup_size");
      }
      checkDiskBudgetForRestore(size);
      String filename = sanitizeFilename(body.optString("filename", "backup.zip"));
      PanelAuth.BackupActionView action = auth.requestBackup(session, PanelAuth.BackupKind.RESTORE, filename, size);
      boolean prompted = prompter.promptBackup(action,
          () -> auth.approveBackup(action.id),
          () -> auth.denyBackup(action.id));
      if (!prompted) {
        auth.denyBackup(action.id);
        throw new PanelHttp.HttpException(503, "frame_unavailable");
      }
      PanelHttp.writeJson(out, 202, backupActionJson(action).toString(), null);
      return;
    }

    if ("/api/backup/status".equals(path)) {
      if (!"GET".equals(method)) throw new PanelHttp.HttpException(405, "method_not_allowed");
      String id = req.query.get("id");
      if (id == null || id.isEmpty()) throw new PanelHttp.HttpException(400, "missing_id");
      PanelAuth.BackupActionView action = auth.getBackupStatus(session, id);
      PanelHttp.writeJson(out, 200, backupActionJson(action).toString(), null);
      return;
    }

    if ("/api/backup/cancel".equals(path)) {
      if (!"POST".equals(method)) throw new PanelHttp.HttpException(405, "method_not_allowed");
      requireJsonMediaType(req);
      readDiscardJson(in, req);
      auth.cancelBackupsForSession(session);
      prompter.dismissBackupPrompt();
      PanelHttp.writeJson(out, 200, "{\"ok\":true}", null);
      return;
    }

    if ("/api/backup/export".equals(path)) {
      if (!"GET".equals(method)) throw new PanelHttp.HttpException(405, "method_not_allowed");
      if (!backupTransferBusy.compareAndSet(false, true)) {
        throw new PanelHttp.HttpException(409, "backup_busy");
      }
      try {
        auth.consumeApprovedBackup(session, PanelAuth.BackupKind.EXPORT);
        socket.setSoTimeout(STREAM_SO_TIMEOUT_MS);
        String filename = "smart-ramka-backup-" + utcDateStamp() + ".zip";
        PanelHttp.writeChunkedBackupHeaders(out, filename);
        PanelHttp.ChunkedOutputStream chunked = new PanelHttp.ChunkedOutputStream(out);
        try {
          store.exportBackup(chunked);
          chunked.finish();
        } catch (Exception streamError) {
          logWarn("Backup export stream aborted");
        }
      } finally {
        backupTransferBusy.set(false);
      }
      return;
    }

    if ("/api/backup/restore".equals(path)) {
      if (!"POST".equals(method)) throw new PanelHttp.HttpException(405, "method_not_allowed");
      String media = PanelHttp.mediaType(req);
      if (!"application/zip".equals(media) && !"application/octet-stream".equals(media)
          && !"application/x-zip-compressed".equals(media)) {
        throw new PanelHttp.HttpException(415, "zip_required");
      }
      if (req.chunked || req.contentLength <= 0L) {
        throw new PanelHttp.HttpException(411, "length_required");
      }
      if (!backupTransferBusy.compareAndSet(false, true)) {
        throw new PanelHttp.HttpException(409, "backup_busy");
      }
      try {
        PanelAuth.BackupActionView approved = auth.consumeApprovedBackup(session, PanelAuth.BackupKind.RESTORE);
        if (req.contentLength != approved.sizeBytes) {
          throw new PanelHttp.HttpException(422, "backup_size_mismatch");
        }
        checkDiskBudgetForRestore(req.contentLength);
        socket.setSoTimeout(STREAM_SO_TIMEOUT_MS);
        PanelHttp.BoundedInputStream bounded = new PanelHttp.BoundedInputStream(in, req.contentLength);
        byte[] magic = new byte[4];
        int magicRead = 0;
        while (magicRead < 4) {
          int n = bounded.read(magic, magicRead, 4 - magicRead);
          if (n < 0) break;
          magicRead += n;
        }
        if (magicRead < 4 || !isZipMagic(magic)) {
          throw new PanelHttp.HttpException(422, "invalid_backup");
        }
        InputStream zipStream = new SequenceInputStream(new ByteArrayInputStream(magic), bounded);
        store.importBackup(zipStream);
        notifyChanged();
        PanelHttp.writeJson(out, 200, "{\"ok\":true}", null);
      } finally {
        backupTransferBusy.set(false);
      }
      return;
    }

    throw new PanelHttp.HttpException(404, "not_found");
  }

  private JSONObject buildSettingsResponse(JSONObject raw, PanelAuth.SessionView session) throws Exception {
    JSONObject copy = raw != null ? new JSONObject(raw.toString()) : new JSONObject();
    copy.put("sessionExpiresAt", PanelAuth.formatIsoUtc(session.expiresAt));
    if (!copy.has("capacity")) {
      JSONObject cap = store.capacity();
      if (cap != null) copy.put("capacity", cap);
    }
    return copy;
  }

  private void checkDiskBudgetForRestore(long restoreBytes) throws Exception {
    long available = store.capacity().getLong("availableBytes");
    if (restoreBytes > available) {
      throw new PanelHttp.HttpException(507, "storage_full");
    }
  }

  private void notifyChanged() {
    if (onChanged == null) return;
    try {
      onChanged.run();
    } catch (Throwable ignored) {
      logWarn("onChanged callback failed");
    }
  }

  private static JSONObject backupActionJson(PanelAuth.BackupActionView action) throws JSONException {
    JSONObject o = new JSONObject();
    o.put("actionId", action.id);
    o.put("kind", action.kind.wire);
    o.put("status", action.status);
    o.put("expiresAt", PanelAuth.formatIsoUtc(action.expiresAt));
    return o;
  }

  private static void requireJsonMediaType(PanelHttp.RequestHead req) throws PanelHttp.HttpException {
    if (!"application/json".equals(PanelHttp.mediaType(req))) {
      throw new PanelHttp.HttpException(415, "json_required");
    }
  }

  private static JSONObject parseJsonBody(InputStream in, PanelHttp.RequestHead req, int maxBytes)
      throws IOException, PanelHttp.HttpException {
    byte[] raw = PanelHttp.readBoundedBody(in, req, maxBytes);
    try {
      return new JSONObject(new String(raw, StandardCharsets.UTF_8));
    } catch (JSONException e) {
      throw new PanelHttp.HttpException(400, "invalid_json");
    }
  }

  private static void readDiscardJson(InputStream in, PanelHttp.RequestHead req)
      throws IOException, PanelHttp.HttpException {
    if (req.contentLength > 0) {
      PanelHttp.readBoundedBody(in, req, MAX_SMALL_JSON_BYTES);
    }
  }

  private static boolean isZipMagic(byte[] magic) {
    return magic[0] == 0x50 && magic[1] == 0x4B
        && ((magic[2] == 0x03 && magic[3] == 0x04)
            || (magic[2] == 0x05 && magic[3] == 0x06));
  }

  private static boolean isStorageFullError(IOException e) {
    String msg = e.getMessage();
    if (msg == null) return false;
    String lower = msg.toLowerCase(Locale.US);
    return lower.contains("no space") || lower.contains("enospc")
        || lower.contains("disk full") || lower.contains("storage_full")
        || lower.contains("insufficient storage");
  }

  private static String applyPreferredLanguage(String html, PanelHttp.RequestHead req) {
    boolean english = prefersEnglish(req);
    String target = english ? "en" : "pl";
    if (html.contains("<html lang=\"pl\"")) {
      return html.replace("<html lang=\"pl\"", "<html lang=\"" + target + "\"");
    }
    if (html.contains("<html lang=\"en\"")) {
      return html.replace("<html lang=\"en\"", "<html lang=\"" + target + "\"");
    }
    return html;
  }

  private static boolean prefersEnglish(PanelHttp.RequestHead req) {
    String override = req.query.get("lang");
    if ("pl".equals(override)) return false;
    if ("en".equals(override)) return true;
    String accept = req.header("accept-language");
    if (accept != null && !accept.isEmpty()) {
      String first = accept.split(",")[0].trim().toLowerCase(Locale.US);
      if (!first.isEmpty() && !"*".equals(first)) {
        return !(first.equals("pl") || first.startsWith("pl-") || first.startsWith("pl;"));
      }
    }
    try {
      return FrameRegion.current.english;
    } catch (Throwable ignored) {
      return false;
    }
  }

  static String sanitizeAssetPath(String rel) {
    if (rel == null || rel.isEmpty() || rel.length() > 160) return null;
    if (rel.startsWith("/") || rel.contains("..") || rel.contains("\\")) return null;
    for (int i = 0; i < rel.length(); i++) {
      char c = rel.charAt(i);
      boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
          || (c >= '0' && c <= '9') || c == '/' || c == '.' || c == '-' || c == '_';
      if (!ok) return null;
    }
    return rel;
  }

  private static boolean isSafeAssetId(String id) {
    if (id == null || id.isEmpty() || id.length() > 64) return false;
    for (int i = 0; i < id.length(); i++) {
      char c = id.charAt(i);
      boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
          || (c >= '0' && c <= '9') || c == '-' || c == '_';
      if (!ok) return false;
    }
    return true;
  }

  private static String sanitizeFilename(String raw) {
    if (raw == null) return "backup.zip";
    int slash = Math.max(raw.lastIndexOf('/'), raw.lastIndexOf('\\'));
    String base = slash >= 0 ? raw.substring(slash + 1) : raw;
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < base.length() && out.length() < 80; i++) {
      char c = base.charAt(i);
      if (c >= 32 && c < 127 && c != '"' && c != '<' && c != '>') out.append(c);
    }
    return out.length() == 0 ? "backup.zip" : out.toString();
  }

  private static String contentTypeFor(String path) {
    String lower = path.toLowerCase(Locale.US);
    if (lower.endsWith(".js") || lower.endsWith(".mjs")) return "application/javascript; charset=utf-8";
    if (lower.endsWith(".css")) return "text/css; charset=utf-8";
    if (lower.endsWith(".woff2")) return "font/woff2";
    if (lower.endsWith(".svg")) return "image/svg+xml";
    if (lower.endsWith(".png")) return "image/png";
    if (lower.endsWith(".txt")) return "text/plain; charset=utf-8";
    return "application/octet-stream";
  }

  private static String utcDateStamp() {
    SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
    fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
    return fmt.format(new Date());
  }

  private static String errorJson(String code) {
    return "{\"error\":\"" + code + "\"}";
  }

  private static JSONArray fetchOpenMeteoLocations(String query, String lang) throws Exception {
    String endpoint = "https://geocoding-api.open-meteo.com/v1/search?name="
        + URLEncoder.encode(query, "UTF-8") + "&count=6&language=" + lang;
    HttpsURLConnection conn = WeatherClient.openConnection(new URL(endpoint), 10_000);
    try {
      int status = conn.getResponseCode();
      if (status != 200) throw new IOException("Upstream status " + status);
      ByteArrayOutputStream buf = new ByteArrayOutputStream();
      byte[] chunk = new byte[4096];
      try (InputStream is = conn.getInputStream()) {
        int n;
        while ((n = is.read(chunk)) >= 0) {
          if (buf.size() + n > LOCATION_MAX_BYTES) throw new IOException("Upstream response too large");
          buf.write(chunk, 0, n);
        }
      }
      JSONObject parsed = new JSONObject(new String(buf.toByteArray(), StandardCharsets.UTF_8));
      JSONArray results = parsed.optJSONArray("results");
      JSONArray out = new JSONArray();
      if (results != null) {
        int limit = Math.min(results.length(), 6);
        for (int i = 0; i < limit; i++) {
          JSONObject entry = results.optJSONObject(i);
          if (entry == null) continue;
          String name = entry.optString("name", "").trim();
          String tz = entry.optString("timezone", "").trim();
          if (name.isEmpty() || tz.isEmpty()) continue;
          StringBuilder label = new StringBuilder(name);
          String admin1 = entry.optString("admin1", "").trim();
          String country = entry.optString("country", "").trim();
          if (!admin1.isEmpty()) label.append(", ").append(admin1);
          if (!country.isEmpty()) label.append(", ").append(country);
          String labelStr = label.length() > 80 ? label.substring(0, 80) : label.toString();
          JSONObject loc = new JSONObject();
          loc.put("label", labelStr);
          loc.put("latitude", entry.getDouble("latitude"));
          loc.put("longitude", entry.getDouble("longitude"));
          loc.put("timezone", tz);
          out.put(loc);
        }
      }
      return out;
    } finally {
      conn.disconnect();
    }
  }

  private void dismissPairingDialogSafe() {
    if (activePairingDialog == null) return;
    try {
      Handler ui = new Handler(Looper.getMainLooper());
      ui.post(() -> {
        if (activePairingDialog != null) {
          activePairingDialog.dismiss();
          activePairingDialog = null;
        }
      });
    } catch (Throwable ignored) {}
  }

  private final class AndroidFramePrompter implements FramePrompter {
    @Override
    public boolean promptBackup(PanelAuth.BackupActionView action, Runnable onApprove, Runnable onDeny) {
      Activity activity = activeActivity.get();
      if (activity == null || activity.isFinishing() || activity.isDestroyed()) return false;
      try {
        Handler ui = new Handler(Looper.getMainLooper());
        ui.post(() -> {
          if (activity.isFinishing() || activity.isDestroyed()) {
            onDeny.run();
            return;
          }
          if (activeBackupDialog != null) {
            activeBackupDialog.dismiss();
          }
          activeBackupDialog = new BackupConfirmDialog(activity, action, new BackupConfirmDialog.Callback() {
            @Override public void onApprove() {
              activeBackupDialog = null;
              onApprove.run();
            }

            @Override public void onDeny() {
              activeBackupDialog = null;
              onDeny.run();
            }
          });
          activeBackupDialog.show();
        });
        return true;
      } catch (Throwable ignored) {
        return false;
      }
    }

    @Override
    public void dismissBackupPrompt() {
      try {
        Handler ui = new Handler(Looper.getMainLooper());
        ui.post(() -> {
          if (activeBackupDialog != null) {
            activeBackupDialog.dismiss();
            activeBackupDialog = null;
          }
        });
      } catch (Throwable ignored) {}
    }
  }

  private static final class AndroidAssetSource implements AssetSource {
    private final AssetManager manager;

    AndroidAssetSource(AssetManager manager) {
      this.manager = manager;
    }

    @Override
    public byte[] load(String relativePath) throws IOException {
      byte[] fromPhoneDir = tryRead("phone/" + relativePath);
      if (fromPhoneDir != null) return fromPhoneDir;
      if ("index.html".equals(relativePath) || relativePath.startsWith("assets/")
          || "fonts/intern.woff2".equals(relativePath) || "fonts/OFL.txt".equals(relativePath)) {
        return tryRead(relativePath);
      }
      return null;
    }

    private byte[] tryRead(String assetPath) {
      try (InputStream is = manager.open(assetPath)) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[PanelHttp.STREAM_BUFFER_BYTES];
        int n;
        while ((n = is.read(buf)) >= 0) {
          out.write(buf, 0, n);
        }
        return out.toByteArray();
      } catch (IOException ignored) {
        return null;
      }
    }
  }

  private static final class DaemonThreadFactory implements ThreadFactory {
    private final String prefix;
    private int seq;

    DaemonThreadFactory(String prefix) {
      this.prefix = prefix;
    }

    @Override
    public synchronized Thread newThread(Runnable r) {
      Thread t = new Thread(r, prefix + "-" + (++seq));
      t.setDaemon(true);
      return t;
    }
  }

  private static void safeClose(Socket s) {
    try { s.close(); } catch (IOException ignored) {}
  }

  private static void logInfo(String msg) {
    try { Log.i(TAG, msg); } catch (Throwable ignored) {}
  }

  private static void logWarn(String msg) {
    try { Log.w(TAG, msg); } catch (Throwable ignored) {}
  }
}
