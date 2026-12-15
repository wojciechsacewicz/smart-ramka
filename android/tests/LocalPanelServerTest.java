package app.smartramka;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.json.JSONArray;
import org.json.JSONObject;

public final class LocalPanelServerTest {
  private static int assertions;

  private static void check(boolean condition) {
    assertions++;
    if (!condition) throw new AssertionError("Assertion #" + assertions + " failed");
  }

  private static final class HttpReply {
    final int status;
    final Map<String, String> headers;
    final byte[] body;

    HttpReply(int status, Map<String, String> headers, byte[] body) {
      this.status = status;
      this.headers = headers;
      this.body = body;
    }

    String text() {
      return new String(body, StandardCharsets.UTF_8);
    }

    JSONObject json() throws Exception {
      return new JSONObject(text());
    }
  }

  private static HttpReply send(int port, String method, String target, Map<String, String> headers, byte[] body)
      throws Exception {
    try (Socket s = new Socket("127.0.0.1", port)) {
      s.setSoTimeout(5000);
      OutputStream out = s.getOutputStream();
      StringBuilder req = new StringBuilder();
      req.append(method).append(' ').append(target).append(" HTTP/1.1\r\n");
      if (!headers.containsKey("Host")) {
        req.append("Host: 127.0.0.1:").append(port).append("\r\n");
      }
      for (Map.Entry<String, String> e : headers.entrySet()) {
        req.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
      }
      if (body != null && !headers.containsKey("Content-Length")) {
        req.append("Content-Length: ").append(body.length).append("\r\n");
      }
      req.append("\r\n");
      out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
      if (body != null && body.length > 0) out.write(body);
      out.flush();
      s.shutdownOutput();

      InputStream in = new BufferedInputStream(s.getInputStream());
      String statusLine = readLine(in);
      check(statusLine != null && statusLine.startsWith("HTTP/1.1 "));
      int status = Integer.parseInt(statusLine.split(" ")[1]);
      Map<String, String> respHeaders = new LinkedHashMap<String, String>();
      String line;
      while ((line = readLine(in)) != null && !line.isEmpty()) {
        int colon = line.indexOf(':');
        if (colon > 0) {
          respHeaders.put(line.substring(0, colon).trim().toLowerCase(Locale.US),
              line.substring(colon + 1).trim());
        }
      }
      byte[] respBody;
      if ("chunked".equalsIgnoreCase(respHeaders.get("transfer-encoding"))) {
        respBody = readChunked(in);
      } else if (respHeaders.containsKey("content-length")) {
        int len = Integer.parseInt(respHeaders.get("content-length"));
        respBody = new byte[len];
        int off = 0;
        while (off < len) {
          int n = in.read(respBody, off, len - off);
          if (n < 0) break;
          off += n;
        }
      } else {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) baos.write(buf, 0, n);
        respBody = baos.toByteArray();
      }
      return new HttpReply(status, respHeaders, respBody);
    }
  }

  private static String readLine(InputStream in) throws IOException {
    ByteArrayOutputStream buf = new ByteArrayOutputStream(64);
    int b;
    while ((b = in.read()) != -1) {
      if (b == '\n') break;
      if (b != '\r') buf.write(b);
    }
    if (b == -1 && buf.size() == 0) return null;
    return new String(buf.toByteArray(), StandardCharsets.UTF_8);
  }

  private static byte[] readChunked(InputStream in) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    while (true) {
      String sizeLine = readLine(in);
      if (sizeLine == null) throw new IOException("Truncated chunked stream");
      int size = Integer.parseInt(sizeLine.trim(), 16);
      if (size == 0) {
        readLine(in);
        break;
      }
      byte[] chunk = new byte[size];
      int offset = 0;
      while (offset < size) {
        int n = in.read(chunk, offset, size - offset);
        if (n < 0) throw new IOException("Truncated chunk payload");
        offset += n;
      }
      out.write(chunk);
      readLine(in);
    }
    return out.toByteArray();
  }

  private static Map<String, String> map(String... kv) {
    Map<String, String> m = new LinkedHashMap<String, String>();
    for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
    return m;
  }

  private static void deleteRecursive(File file) {
    if (file == null || !file.exists()) return;
    File[] children = file.listFiles();
    if (children != null) {
      for (File child : children) deleteRecursive(child);
    }
    file.delete();
  }

  public static void main(String[] args) throws Exception {
    File tmpDir = new File(System.getProperty("java.io.tmpdir"), "smart-ramka-panel-test-" + System.nanoTime());
    check(tmpDir.mkdirs());
    long reserve = 128L << 20;
    long largeZip = (3L << 30) + 37;
    java.util.concurrent.atomic.AtomicLong usable = new java.util.concurrent.atomic.AtomicLong(largeZip + reserve);
    LocalStore store = new LocalStore(tmpDir, System::currentTimeMillis, new LocalStore.DiskSpace() {
      public long usableBytes(File dir) { return usable.get(); }
      public long totalBytes(File dir) { return 8L << 30; }
    }, reserve);
    AtomicInteger changedCalls = new AtomicInteger();
    AtomicBoolean allowClients = new AtomicBoolean(true);
    AtomicReference<Runnable> pendingApprove = new AtomicReference<Runnable>();
    AtomicReference<Runnable> pendingDeny = new AtomicReference<Runnable>();

    LocalPanelServer.AssetSource assets = rel -> {
      if ("index.html".equals(rel)) {
        return "<!doctype html><html lang=\"pl\"><head></head><body>ok</body></html>".getBytes(StandardCharsets.UTF_8);
      }
      if ("assets/app.js".equals(rel)) {
        return "console.log('ok');".getBytes(StandardCharsets.UTF_8);
      }
      return null;
    };
    LocalPanelServer.NetworkEnv net = new LocalPanelServer.NetworkEnv() {
      @Override public String resolvePrivateWifiIp() { return "127.0.0.1"; }
      @Override public boolean isAllowedClient(InetAddress peer, InetAddress local) {
        return allowClients.get() && LanNetwork.isAllowedClient(peer, local, "127.0.0.1", true);
      }
    };
    LocalPanelServer.FramePrompter prompter = new LocalPanelServer.FramePrompter() {
      @Override public boolean promptBackup(PanelAuth.BackupActionView action, Runnable onApprove, Runnable onDeny) {
        pendingApprove.set(onApprove);
        pendingDeny.set(onDeny);
        return true;
      }
      @Override public void dismissBackupPrompt() {
        pendingApprove.set(null);
        pendingDeny.set(null);
      }
    };
    LocalPanelServer.LocationLookup geo = (q, lang) -> new JSONArray()
        .put(new JSONObject().put("label", "London").put("latitude", 51.5).put("longitude", -0.12).put("timezone", "Europe/London"));

    LocalPanelServer server = new LocalPanelServer(
        store, changedCalls::incrementAndGet, new PanelAuth(), assets, net, prompter, geo, 0, true);
    server.start();
    try {
      int port = server.port();
      check(port > 0 && port != 8765);
      String origin = "http://127.0.0.1:" + port;

      // Static HTML + CSP + language switching.
      HttpReply indexPl = send(port, "GET", "/", map("Accept-Language", "pl-PL,pl;q=0.9"), null);
      check(indexPl.status == 200);
      check(indexPl.text().contains("<html lang=\"pl\">"));
      check(indexPl.headers.get("content-security-policy").contains("frame-ancestors 'none'"));
      check("DENY".equals(indexPl.headers.get("x-frame-options")));

      HttpReply indexEn = send(port, "GET", "/", map("Accept-Language", "en-GB,en;q=0.9"), null);
      check(indexEn.status == 200 && indexEn.text().contains("<html lang=\"en\">"));

      // Path traversal blocked.
      HttpReply traversal = send(port, "GET", "/assets/../secret", map(), null);
      check(traversal.status == 404);

      // DNS rebinding / bad Host rejected.
      HttpReply badHost = send(port, "GET", "/api/settings", map("Host", "evil.example:8480"), null);
      check(badHost.status == 403 && "host_denied".equals(badHost.json().getString("error")));

      // Unauthenticated access blocked.
      check(send(port, "GET", "/api/settings", map(), null).status == 401);
      check(send(port, "GET", "/api/backup/export", map(), null).status == 401);

      // Non-private client blocked.
      allowClients.set(false);
      HttpReply lanBlocked = send(port, "GET", "/", map(), null);
      check(lanBlocked.status == 403 && "lan_only".equals(lanBlocked.json().getString("error")));
      allowClients.set(true);

      // Start pairing session -> QR URL puts secret ONLY in fragment.
      LocalPanelServer.PairingStart pairing = server.startPairingSession(null);
      check(pairing != null);
      int hashIdx = pairing.setupUrl.indexOf("#pair=");
      check(hashIdx > 0);
      String[] pairParts = pairing.setupUrl.substring(hashIdx + 6).split("\\.");
      check(pairParts.length == 2 && pairParts[0].length() == 22 && pairParts[1].length() == 43);

      // Claim without Origin rejected.
      byte[] claimBody = new JSONObject().put("id", pairParts[0]).put("secret", pairParts[1]).toString().getBytes(StandardCharsets.UTF_8);
      HttpReply noOrigin = send(port, "POST", "/api/pair/claim", map("Content-Type", "application/json"), claimBody);
      check(noOrigin.status == 403 && "origin_denied".equals(noOrigin.json().getString("error")));

      // Claim with valid Origin succeeds.
      HttpReply claimed = send(port, "POST", "/api/pair/claim",
          map("Content-Type", "application/json", "Origin", origin), claimBody);
      check(claimed.status == 200);
      JSONObject claimJson = claimed.json();
      String csrf = claimJson.getString("csrfToken");
      check(claimJson.getString("comparisonCode").matches("[0-9]{6}"));
      String setCookie = claimed.headers.get("set-cookie");
      check(setCookie != null && setCookie.contains("HttpOnly") && setCookie.contains("SameSite=Strict"));
      String cookieHeader = setCookie.split(";")[0];

      // Before physical approval on frame, settings are forbidden.
      HttpReply preApprove = send(port, "GET", "/api/settings", map("Cookie", cookieHeader), null);
      check(preApprove.status == 403 && "approval_required".equals(preApprove.json().getString("error")));

      // Physical approval on frame.
      check(server.approvePairing(pairing.id));
      HttpReply sessionPoll = send(port, "GET", "/api/pair/session", map("Cookie", cookieHeader), null);
      check(sessionPoll.status == 200 && "approved".equals(sessionPoll.json().getString("status")));

      // Fetch settings & locations.
      HttpReply settingsResp = send(port, "GET", "/api/settings", map("Cookie", cookieHeader), null);
      check(settingsResp.status == 200);
      JSONObject settings = settingsResp.json();
      int rev = settings.getInt("revision");
      check(settings.has("sessionExpiresAt"));

      HttpReply locResp = send(port, "GET", "/api/settings/locations?lang=en&q=London", map("Cookie", cookieHeader), null);
      check(locResp.status == 200 && locResp.json().getJSONArray("locations").length() == 1);

      // Upload valid minimal JPEG + fetch back.
      byte[] jpeg = new byte[] {
          (byte) 0xFF, (byte) 0xD8,
          (byte) 0xFF, (byte) 0xC0, 0x00, 0x0B, 0x08, 0x03, 0x20, 0x05, 0x00, 0x01, 0x01, 0x11, 0x00,
          (byte) 0xFF, (byte) 0xD9
      };
      HttpReply badJpeg = send(port, "POST", "/api/settings/background",
          map("Cookie", cookieHeader, "Origin", origin, "X-Ramka-CSRF", csrf, "Content-Type", "image/jpeg"),
          new byte[] { 1, 2, 3, 4 });
      check(badJpeg.status == 422 && "invalid_image".equals(badJpeg.json().getString("error")));

      HttpReply uploadResp = send(port, "POST", "/api/settings/background",
          map("Cookie", cookieHeader, "Origin", origin, "X-Ramka-CSRF", csrf, "Content-Type", "image/jpeg"),
          jpeg);
      check(uploadResp.status == 201);
      String assetId = uploadResp.json().getString("assetId");
      check(assetId != null && !assetId.isEmpty());

      HttpReply fetchedAsset = send(port, "GET", "/api/settings/background/" + assetId, map("Cookie", cookieHeader), null);
      check(fetchedAsset.status == 200 && fetchedAsset.body.length == jpeg.length);

      // PATCH without CSRF rejected; valid PATCH updates & invokes onChanged; stale revision -> 409.
      JSONObject patchPayload = new JSONObject()
          .put("expectedRevision", rev)
          .put("household", new JSONObject().put("language", "en"));
      byte[] patchBytes = patchPayload.toString().getBytes(StandardCharsets.UTF_8);
      check(send(port, "PATCH", "/api/settings",
          map("Cookie", cookieHeader, "Origin", origin, "Content-Type", "application/json"), patchBytes).status == 403);

      int beforeChange = changedCalls.get();
      JSONObject badDrawing = new JSONObject().put("expectedRevision", rev).put("display", new JSONObject()
          .put("screensaver", new JSONObject().put("note", new JSONObject().put("drawing", "data:image/jpeg;base64,AAAA"))));
      HttpReply rejectedDrawing = send(port, "PATCH", "/api/settings",
          map("Cookie", cookieHeader, "Origin", origin, "X-Ramka-CSRF", csrf, "Content-Type", "application/json"),
          badDrawing.toString().getBytes(StandardCharsets.UTF_8));
      check(rejectedDrawing.status == 422 && "invalid_drawing".equals(rejectedDrawing.json().getString("error")));
      check(changedCalls.get() == beforeChange && store.settings().getInt("revision") == rev);
      Map<String, String> jsonHeaders = map("Cookie", cookieHeader, "Origin", origin,
          "X-Ramka-CSRF", csrf, "Content-Type", "application/json");
      for (String invalid : new String[] {"+1", "-0", "9223372036854775808"}) {
        jsonHeaders.put("Content-Length", invalid);
        check(send(port, "PATCH", "/api/settings", jsonHeaders, null).status == 400);
      }
      jsonHeaders.put("Content-Length", String.valueOf(LocalPanelServer.MAX_JSON_BODY_BYTES + 1));
      check(send(port, "PATCH", "/api/settings", jsonHeaders, null).status == 413);
      jsonHeaders.remove("Content-Length");
      byte[] largePatch = java.util.Arrays.copyOf(patchBytes, LocalPanelServer.MAX_JSON_BODY_BYTES);
      java.util.Arrays.fill(largePatch, patchBytes.length, largePatch.length, (byte) ' ');
      HttpReply patched = send(port, "PATCH", "/api/settings",
          map("Cookie", cookieHeader, "Origin", origin, "X-Ramka-CSRF", csrf, "Content-Type", "application/json"),
          largePatch);
      check(patched.status == 200);
      check(patched.json().getInt("revision") == rev + 1);
      check(changedCalls.get() == beforeChange + 1);

      HttpReply conflict = send(port, "PATCH", "/api/settings",
          map("Cookie", cookieHeader, "Origin", origin, "X-Ramka-CSRF", csrf, "Content-Type", "application/json"),
          patchBytes);
      check(conflict.status == 409 && "settings_conflict".equals(conflict.json().getString("error")));
      check(changedCalls.get() == beforeChange + 1);

      // Backup export requires physical confirmation, streams ZIP via chunked encoding, single-use.
      check(send(port, "GET", "/api/backup/export", map("Cookie", cookieHeader), null).status == 403);
      HttpReply expReq = send(port, "POST", "/api/backup/export/request",
          map("Cookie", cookieHeader, "Origin", origin, "X-Ramka-CSRF", csrf, "Content-Type", "application/json"),
          "{}".getBytes(StandardCharsets.UTF_8));
      check(expReq.status == 202);
      String expActionId = expReq.json().getString("actionId");
      check(pendingApprove.get() != null);
      pendingApprove.get().run();

      HttpReply expStatus = send(port, "GET", "/api/backup/status?id=" + expActionId, map("Cookie", cookieHeader), null);
      check(expStatus.status == 200 && "approved".equals(expStatus.json().getString("status")));

      HttpReply exported = send(port, "GET", "/api/backup/export",
          map("Cookie", cookieHeader, "Sec-Fetch-Site", "same-origin"), null);
      check(exported.status == 200);
      check("application/zip".equals(exported.headers.get("content-type")));
      check(exported.body.length >= 22 && exported.body[0] == 0x50 && exported.body[1] == 0x4B);
      int zipEntries = 0;
      try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(exported.body))) {
        ZipEntry entry;
        while ((entry = zis.getNextEntry()) != null) {
          zipEntries++;
          zis.closeEntry();
        }
      }
      check(zipEntries >= 1);
      // Export grant is single-use.
      check(send(port, "GET", "/api/backup/export", map("Cookie", cookieHeader), null).status == 403);

      // Backup restore requires physical confirmation & exact size match & streams ZIP into store.
      byte[] backupZip = exported.body;
      byte[] restoreMeta = new JSONObject().put("filename", "frame.zip").put("size", backupZip.length).toString().getBytes(StandardCharsets.UTF_8);
      String requestPath = "/api/backup/restore/request";
      byte[] largeMeta = new JSONObject().put("size", largeZip).toString().getBytes(StandardCharsets.UTF_8);
      usable.decrementAndGet();
      check(send(port, "POST", requestPath, jsonHeaders, largeMeta).status == 507);
      usable.incrementAndGet();
      Map<String, String> zipHeaders = map("Cookie", cookieHeader, "Origin", origin,
          "X-Ramka-CSRF", csrf, "Content-Type", "application/zip", "Content-Length", String.valueOf(largeZip));
      check(send(port, "POST", requestPath, jsonHeaders, largeMeta).status == 202);
      pendingApprove.get().run();
      usable.set(reserve);
      check(send(port, "POST", "/api/backup/restore", zipHeaders, null).status == 507);
      check(send(port, "POST", requestPath, jsonHeaders, restoreMeta).status == 507);
      usable.set(largeZip + reserve);
      check(send(port, "POST", requestPath, jsonHeaders, largeMeta).status == 202);
      pendingApprove.get().run();
      HttpReply badMagic = send(port, "POST", "/api/backup/restore", zipHeaders, new byte[4]);
      check(badMagic.status == 422 && "invalid_backup".equals(badMagic.json().getString("error")));
      int beforeTruncation = store.settings().getInt("revision");
      check(send(port, "POST", requestPath, jsonHeaders, largeMeta).status == 202);
      pendingApprove.get().run();
      HttpReply truncated = send(port, "POST", "/api/backup/restore", zipHeaders, backupZip);
      check(truncated.status == 400 && "truncated_body".equals(truncated.json().getString("error")));
      check(store.settings().getInt("revision") == beforeTruncation);
      check(send(port, "POST", "/api/backup/restore", zipHeaders, null).status == 403);
      HttpReply resReq = send(port, "POST", "/api/backup/restore/request",
          map("Cookie", cookieHeader, "Origin", origin, "X-Ramka-CSRF", csrf, "Content-Type", "application/json"),
          restoreMeta);
      check(resReq.status == 202);
      pendingApprove.get().run();

      // Mismatched size rejected.
      HttpReply wrongSize = send(port, "POST", "/api/backup/restore",
          map("Cookie", cookieHeader, "Origin", origin, "X-Ramka-CSRF", csrf, "Content-Type", "application/zip"),
          new byte[] { 0x50, 0x4B, 0x03, 0x04 });
      check(wrongSize.status == 422 && "backup_size_mismatch".equals(wrongSize.json().getString("error")));

      // Re-request & approve real restore.
      HttpReply resReq2 = send(port, "POST", "/api/backup/restore/request",
          map("Cookie", cookieHeader, "Origin", origin, "X-Ramka-CSRF", csrf, "Content-Type", "application/json"),
          restoreMeta);
      check(resReq2.status == 202);
      pendingApprove.get().run();

      int beforeRestore = changedCalls.get();
      HttpReply restored = send(port, "POST", "/api/backup/restore",
          map("Cookie", cookieHeader, "Origin", origin, "X-Ramka-CSRF", csrf, "Content-Type", "application/zip"),
          backupZip);
      check(restored.status == 200 && restored.json().getBoolean("ok"));
      check(changedCalls.get() == beforeRestore + 1);

      // Multi-chunk streaming test (> 64 KiB across multiple HTTP chunks) & cancel flow.
      HttpReply cancelReq = send(port, "POST", "/api/backup/export/request",
          map("Cookie", cookieHeader, "Origin", origin, "X-Ramka-CSRF", csrf, "Content-Type", "application/json"),
          "{}".getBytes(StandardCharsets.UTF_8));
      check(cancelReq.status == 202);
      String cancelActionId = cancelReq.json().getString("actionId");
      HttpReply cancelled = send(port, "POST", "/api/backup/cancel",
          map("Cookie", cookieHeader, "Origin", origin, "X-Ramka-CSRF", csrf, "Content-Type", "application/json"),
          "{}".getBytes(StandardCharsets.UTF_8));
      check(cancelled.status == 200);
      HttpReply cancelStatus = send(port, "GET", "/api/backup/status?id=" + cancelActionId, map("Cookie", cookieHeader), null);
      check(cancelStatus.status == 200 && "denied".equals(cancelStatus.json().getString("status")));

      // Verify ChunkedOutputStream + BoundedInputStream multi-chunk round-trip (256 KiB).
      byte[] large = new byte[256 * 1024];
      for (int i = 0; i < large.length; i++) large[i] = (byte) (i * 31);
      ByteArrayOutputStream chunkWire = new ByteArrayOutputStream();
      PanelHttp.ChunkedOutputStream cos = new PanelHttp.ChunkedOutputStream(chunkWire);
      cos.write(large, 0, 10000);
      cos.write(large, 10000, large.length - 10000);
      cos.finish();
      byte[] unchunked = readChunked(new ByteArrayInputStream(chunkWire.toByteArray()));
      check(unchunked.length == large.length);
      for (int i = 0; i < large.length; i += 997) check(unchunked[i] == large[i]);
      PanelHttp.BoundedInputStream bis = new PanelHttp.BoundedInputStream(new ByteArrayInputStream(large), large.length);
      byte[] drainBuf = new byte[4096];
      int totalRead = 0;
      int nRead;
      while ((nRead = bis.read(drainBuf)) >= 0) totalRead += nRead;
      check(totalRead == large.length && bis.remaining() == 0L);

      // Disconnect revokes session immediately.
      HttpReply done = send(port, "POST", "/api/pair/done",
          map("Cookie", cookieHeader, "Origin", origin, "X-Ramka-CSRF", csrf, "Content-Type", "application/json"),
          "{}".getBytes(StandardCharsets.UTF_8));
      check(done.status == 200 && done.headers.get("set-cookie").contains("Max-Age=0"));
      check(send(port, "GET", "/api/settings", map("Cookie", cookieHeader), null).status == 401);

      System.out.println(assertions + " local panel server integration assertions passed");
    } finally {
      server.stop();
      deleteRecursive(tmpDir);
    }
  }
}
