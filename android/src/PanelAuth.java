package app.smartramka;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

final class PanelAuth {
  static final long PAIRING_TTL_MS = 5L * 60_000L;
  static final long SESSION_TTL_MS = 15L * 60_000L;
  static final long BACKUP_CONFIRM_TTL_MS = 2L * 60_000L;
  static final long BACKUP_GRANT_TTL_MS = 2L * 60_000L;
  static final int MAX_SESSIONS = 4;
  static final int CLAIM_RATE_LIMIT = 20;
  static final int API_RATE_LIMIT = 120;
  static final long RATE_WINDOW_MS = 60_000L;
  static final String SESSION_COOKIE = "ramka_session";

  interface Clock {
    long nowMs();
  }

  interface PairingListener {
    void onPairingChanged(PairingSnapshot snapshot);
  }

  enum BackupKind {
    EXPORT("export"),
    RESTORE("restore");

    final String wire;
    BackupKind(String wire) { this.wire = wire; }
  }

  static final class AuthException extends Exception {
    private static final long serialVersionUID = 1L;
    final int status;
    final String code;

    AuthException(int status, String code) {
      super(code);
      this.status = status;
      this.code = code;
    }
  }

  static final class PairingCreated {
    final String id;
    final String secret;
    final long expiresAt;

    PairingCreated(String id, String secret, long expiresAt) {
      this.id = id;
      this.secret = secret;
      this.expiresAt = expiresAt;
    }
  }

  static final class PairingSnapshot {
    final String id;
    final String status;
    final String comparisonCode;
    final long expiresAt;

    PairingSnapshot(String id, String status, String comparisonCode, long expiresAt) {
      this.id = id;
      this.status = status;
      this.comparisonCode = comparisonCode;
      this.expiresAt = expiresAt;
    }
  }

  static final class ClaimResult {
    final String sessionToken;
    final String csrfToken;
    final String comparisonCode;
    final long expiresAt;

    ClaimResult(String sessionToken, String csrfToken, String comparisonCode, long expiresAt) {
      this.sessionToken = sessionToken;
      this.csrfToken = csrfToken;
      this.comparisonCode = comparisonCode;
      this.expiresAt = expiresAt;
    }
  }

  static final class SessionView {
    final String tokenHash;
    final String pairingId;
    final boolean approved;
    final String comparisonCode;
    final long expiresAt;

    SessionView(String tokenHash, String pairingId, boolean approved, String comparisonCode, long expiresAt) {
      this.tokenHash = tokenHash;
      this.pairingId = pairingId;
      this.approved = approved;
      this.comparisonCode = comparisonCode;
      this.expiresAt = expiresAt;
    }
  }

  static final class BackupActionView {
    final String id;
    final BackupKind kind;
    final String status;
    final String filename;
    final long sizeBytes;
    final long expiresAt;

    BackupActionView(String id, BackupKind kind, String status, String filename, long sizeBytes, long expiresAt) {
      this.id = id;
      this.kind = kind;
      this.status = status;
      this.filename = filename;
      this.sizeBytes = sizeBytes;
      this.expiresAt = expiresAt;
    }
  }

  private static final class Pairing {
    final String id;
    final byte[] secretHash;
    final long expiresAt;
    String sessionHash;
    String comparisonCode;
    boolean approved;
    boolean revoked;

    Pairing(String id, byte[] secretHash, long expiresAt) {
      this.id = id;
      this.secretHash = secretHash;
      this.expiresAt = expiresAt;
    }
  }

  private static final class Session {
    final String tokenHash;
    final String pairingId;
    final byte[] csrfHash;
    final long expiresAt;
    boolean approved;
    boolean revoked;

    Session(String tokenHash, String pairingId, byte[] csrfHash, long expiresAt) {
      this.tokenHash = tokenHash;
      this.pairingId = pairingId;
      this.csrfHash = csrfHash;
      this.expiresAt = expiresAt;
    }
  }

  private static final class BackupAction {
    final String id;
    final String sessionHash;
    final BackupKind kind;
    final String filename;
    final long sizeBytes;
    long expiresAt;
    boolean approved;
    boolean denied;
    boolean consumed;

    BackupAction(String id, String sessionHash, BackupKind kind, String filename, long sizeBytes, long expiresAt) {
      this.id = id;
      this.sessionHash = sessionHash;
      this.kind = kind;
      this.filename = filename;
      this.sizeBytes = sizeBytes;
      this.expiresAt = expiresAt;
    }
  }

  private static final class RateWindow {
    long startMs;
    int count;

    RateWindow(long startMs) {
      this.startMs = startMs;
      this.count = 1;
    }
  }

  private static final char[] BASE64URL =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray();

  private final SecureRandom random = new SecureRandom();
  private final Clock clock;
  private final Map<String, Pairing> pairings = new LinkedHashMap<String, Pairing>();
  private final Map<String, Session> sessions = new LinkedHashMap<String, Session>();
  private final Map<String, BackupAction> backupActions = new LinkedHashMap<String, BackupAction>();
  private final Map<String, RateWindow> rateLimits = new HashMap<String, RateWindow>();
  private volatile PairingListener pairingListener;

  PanelAuth() {
    this(System::currentTimeMillis);
  }

  PanelAuth(Clock clock) {
    this.clock = clock;
  }

  void setPairingListener(PairingListener listener) {
    this.pairingListener = listener;
  }

  synchronized void clearPairingListener(PairingListener listener) {
    if (this.pairingListener == listener) {
      this.pairingListener = null;
    }
  }

  synchronized void checkApiRate(String clientIp) throws AuthException {
    enforceRateLimit("api:" + safeKey(clientIp), API_RATE_LIMIT);
  }

  synchronized PairingCreated createPairing() {
    long now = clock.nowMs();
    pruneLocked(now);
    for (Pairing p : pairings.values()) {
      if (!p.approved && !p.revoked) {
        p.revoked = true;
        if (p.sessionHash != null) {
          Session s = sessions.get(p.sessionHash);
          if (s != null) s.revoked = true;
        }
      }
    }
    String id = randomToken(16);
    String secret = randomToken(32);
    long expiresAt = now + PAIRING_TTL_MS;
    Pairing pairing = new Pairing(id, sha256(secret), expiresAt);
    pairings.put(id, pairing);
    return new PairingCreated(id, secret, expiresAt);
  }

  synchronized PairingSnapshot pairingSnapshot(String pairingId) {
    long now = clock.nowMs();
    Pairing p = pairings.get(pairingId);
    if (p == null) return new PairingSnapshot(pairingId, "revoked", null, now);
    return snapshotLocked(p, now);
  }

  ClaimResult claimPairing(String id, String secret, String clientIp) throws AuthException {
    PairingSnapshot notify = null;
    ClaimResult result;
    synchronized (this) {
      long now = clock.nowMs();
      pruneLocked(now);
      enforceRateLimit("claim:" + safeKey(clientIp), CLAIM_RATE_LIMIT);
      if (!isToken(id, 22) || !isToken(secret, 43)) {
        throw new AuthException(409, "pairing_unavailable");
      }
      Pairing p = pairings.get(id);
      if (p == null || p.revoked || p.sessionHash != null || p.expiresAt <= now) {
        throw new AuthException(409, "pairing_unavailable");
      }
      if (!MessageDigest.isEqual(p.secretHash, sha256(secret))) {
        throw new AuthException(409, "pairing_unavailable");
      }
      String sessionToken = randomToken(32);
      String csrfToken = randomToken(32);
      String sessionHash = base64Url(sha256(sessionToken));
      String code = String.format(Locale.US, "%06d", random.nextInt(1_000_000));
      long sessionExpires = now + SESSION_TTL_MS;
      p.sessionHash = sessionHash;
      p.comparisonCode = code;
      Session session = new Session(sessionHash, p.id, sha256(csrfToken), sessionExpires);
      evictOverflowSessionsLocked();
      sessions.put(sessionHash, session);
      notify = snapshotLocked(p, now);
      result = new ClaimResult(sessionToken, csrfToken, code, sessionExpires);
    }
    notifyPairing(notify);
    return result;
  }

  boolean approvePairing(String pairingId) {
    PairingSnapshot notify = null;
    boolean ok = false;
    synchronized (this) {
      long now = clock.nowMs();
      Pairing p = pairings.get(pairingId);
      if (p != null && !p.revoked && !p.approved && p.sessionHash != null && p.expiresAt > now) {
        Session s = sessions.get(p.sessionHash);
        if (s != null && !s.revoked && s.expiresAt > now) {
          p.approved = true;
          s.approved = true;
          ok = true;
        }
      }
      if (p != null) notify = snapshotLocked(p, now);
    }
    if (notify != null) notifyPairing(notify);
    return ok;
  }

  void revokePairing(String pairingId) {
    PairingSnapshot notify = null;
    synchronized (this) {
      long now = clock.nowMs();
      Pairing p = pairings.get(pairingId);
      if (p != null) {
        p.revoked = true;
        if (p.sessionHash != null) {
          Session s = sessions.get(p.sessionHash);
          if (s != null) {
            s.revoked = true;
            denyBackupsForSessionLocked(s.tokenHash);
          }
        }
        notify = snapshotLocked(p, now);
      }
    }
    if (notify != null) notifyPairing(notify);
  }

  void revokeSession(SessionView view) {
    PairingSnapshot notify = null;
    synchronized (this) {
      long now = clock.nowMs();
      Session s = sessions.get(view.tokenHash);
      if (s != null) {
        s.revoked = true;
        denyBackupsForSessionLocked(s.tokenHash);
      }
      Pairing p = pairings.get(view.pairingId);
      if (p != null) {
        p.revoked = true;
        notify = snapshotLocked(p, now);
      }
    }
    if (notify != null) notifyPairing(notify);
  }

  synchronized void revokeAll() {
    for (Pairing p : pairings.values()) p.revoked = true;
    for (Session s : sessions.values()) s.revoked = true;
    for (BackupAction b : backupActions.values()) b.denied = true;
    pairings.clear();
    sessions.clear();
    backupActions.clear();
  }

  synchronized int activeApprovedSessionCount() {
    long now = clock.nowMs();
    pruneLocked(now);
    int count = 0;
    for (Session s : sessions.values()) {
      if (s.approved && !s.revoked && s.expiresAt > now) {
        Pairing p = pairings.get(s.pairingId);
        if (p != null && !p.revoked) count++;
      }
    }
    return count;
  }

  synchronized SessionView requireSession(String sessionToken, boolean requireApproved) throws AuthException {
    long now = clock.nowMs();
    pruneLocked(now);
    if (!isToken(sessionToken, 43)) {
      throw new AuthException(401, "session_required");
    }
    String hash = base64Url(sha256(sessionToken));
    Session s = sessions.get(hash);
    if (s == null || s.revoked || s.expiresAt <= now) {
      throw new AuthException(401, "session_expired");
    }
    Pairing p = pairings.get(s.pairingId);
    if (p == null || p.revoked || (!s.approved && p.expiresAt <= now)) {
      throw new AuthException(401, "session_expired");
    }
    if (requireApproved && !s.approved) {
      throw new AuthException(403, "approval_required");
    }
    return new SessionView(s.tokenHash, s.pairingId, s.approved, p.comparisonCode, s.expiresAt);
  }

  synchronized void requireCsrf(SessionView view, String csrfHeader) throws AuthException {
    Session s = sessions.get(view.tokenHash);
    if (s == null || csrfHeader == null || !isToken(csrfHeader, 43)
        || !MessageDigest.isEqual(s.csrfHash, sha256(csrfHeader))) {
      throw new AuthException(403, "csrf_denied");
    }
  }

  synchronized BackupActionView requestBackup(SessionView session, BackupKind kind, String filename, long sizeBytes)
      throws AuthException {
    long now = clock.nowMs();
    pruneLocked(now);
    denyBackupsForSessionLocked(session.tokenHash);
    String id = randomToken(16);
    long expiresAt = now + BACKUP_CONFIRM_TTL_MS;
    BackupAction action = new BackupAction(id, session.tokenHash, kind, filename, sizeBytes, expiresAt);
    backupActions.put(id, action);
    return toViewLocked(action, now);
  }

  synchronized boolean approveBackup(String actionId) {
    long now = clock.nowMs();
    BackupAction action = backupActions.get(actionId);
    if (action == null || action.denied || action.consumed || action.approved || action.expiresAt <= now) {
      return false;
    }
    Session s = sessions.get(action.sessionHash);
    if (s == null || s.revoked || !s.approved || s.expiresAt <= now) {
      action.denied = true;
      return false;
    }
    action.approved = true;
    action.expiresAt = Math.min(s.expiresAt, now + BACKUP_GRANT_TTL_MS);
    return true;
  }

  synchronized void denyBackup(String actionId) {
    BackupAction action = backupActions.get(actionId);
    if (action != null) action.denied = true;
  }

  synchronized void cancelBackupsForSession(SessionView session) {
    denyBackupsForSessionLocked(session.tokenHash);
  }

  synchronized BackupActionView getBackupStatus(SessionView session, String actionId) throws AuthException {
    long now = clock.nowMs();
    BackupAction action = backupActions.get(actionId);
    if (action == null || !action.sessionHash.equals(session.tokenHash)) {
      throw new AuthException(404, "not_found");
    }
    return toViewLocked(action, now);
  }

  synchronized BackupActionView consumeApprovedBackup(SessionView session, BackupKind expectedKind)
      throws AuthException {
    long now = clock.nowMs();
    pruneLocked(now);
    BackupAction match = null;
    for (BackupAction action : backupActions.values()) {
      if (action.sessionHash.equals(session.tokenHash)
          && action.kind == expectedKind
          && action.approved
          && !action.denied
          && !action.consumed
          && action.expiresAt > now) {
        match = action;
      }
    }
    if (match == null) {
      throw new AuthException(403, "confirmation_required");
    }
    match.consumed = true;
    return toViewLocked(match, now);
  }

  private void denyBackupsForSessionLocked(String sessionHash) {
    for (BackupAction action : backupActions.values()) {
      if (action.sessionHash.equals(sessionHash) && !action.consumed) {
        action.denied = true;
      }
    }
  }

  private BackupActionView toViewLocked(BackupAction action, long now) {
    String status;
    if (action.consumed) status = "consumed";
    else if (action.denied) status = "denied";
    else if (action.expiresAt <= now) status = "expired";
    else if (action.approved) status = "approved";
    else status = "pending";
    return new BackupActionView(action.id, action.kind, status, action.filename, action.sizeBytes, action.expiresAt);
  }

  private PairingSnapshot snapshotLocked(Pairing p, long now) {
    Session s = p.sessionHash != null ? sessions.get(p.sessionHash) : null;
    long expiresAt = p.approved && s != null ? s.expiresAt : p.expiresAt;
    String status;
    if (p.revoked || (s != null && s.revoked)) status = "revoked";
    else if (expiresAt <= now || (p.approved && s == null)) status = "expired";
    else if (p.approved) status = "approved";
    else if (p.sessionHash != null) status = "claimed";
    else status = "pending";
    return new PairingSnapshot(p.id, status, p.comparisonCode, expiresAt);
  }

  private void notifyPairing(PairingSnapshot snapshot) {
    PairingListener listener = pairingListener;
    if (listener != null && snapshot != null) {
      listener.onPairingChanged(snapshot);
    }
  }

  private void enforceRateLimit(String key, int limit) throws AuthException {
    long now = clock.nowMs();
    if (rateLimits.size() > 64) {
      Iterator<Map.Entry<String, RateWindow>> it = rateLimits.entrySet().iterator();
      while (it.hasNext()) {
        if (now - it.next().getValue().startMs >= RATE_WINDOW_MS) it.remove();
      }
    }
    RateWindow window = rateLimits.get(key);
    if (window == null || now - window.startMs >= RATE_WINDOW_MS) {
      rateLimits.put(key, new RateWindow(now));
      return;
    }
    window.count++;
    if (window.count > limit) {
      throw new AuthException(429, "rate_limited");
    }
  }

  private void evictOverflowSessionsLocked() {
    while (sessions.size() >= MAX_SESSIONS) {
      Iterator<Map.Entry<String, Session>> it = sessions.entrySet().iterator();
      if (!it.hasNext()) break;
      Map.Entry<String, Session> oldest = it.next();
      oldest.getValue().revoked = true;
      denyBackupsForSessionLocked(oldest.getKey());
      it.remove();
    }
  }

  private void pruneLocked(long now) {
    Iterator<Map.Entry<String, Session>> sit = sessions.entrySet().iterator();
    while (sit.hasNext()) {
      Session s = sit.next().getValue();
      if (s.revoked || s.expiresAt <= now) {
        denyBackupsForSessionLocked(s.tokenHash);
        sit.remove();
      }
    }
    Iterator<Map.Entry<String, Pairing>> pit = pairings.entrySet().iterator();
    while (pit.hasNext()) {
      Pairing p = pit.next().getValue();
      boolean hasLiveSession = p.sessionHash != null && sessions.containsKey(p.sessionHash);
      if ((p.revoked || p.expiresAt <= now) && !hasLiveSession) {
        pit.remove();
      }
    }
    Iterator<Map.Entry<String, BackupAction>> bit = backupActions.entrySet().iterator();
    while (bit.hasNext()) {
      BackupAction a = bit.next().getValue();
      if ((a.consumed || a.denied || a.expiresAt <= now) && (now - a.expiresAt > 60_000L || !sessions.containsKey(a.sessionHash))) {
        bit.remove();
      }
    }
  }

  private String randomToken(int byteCount) {
    byte[] bytes = new byte[byteCount];
    random.nextBytes(bytes);
    return base64Url(bytes);
  }

  static boolean isToken(String value, int expectedLength) {
    if (value == null || value.length() != expectedLength) return false;
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
          || (c >= '0' && c <= '9') || c == '-' || c == '_';
      if (!ok) return false;
    }
    return true;
  }

  static byte[] sha256(String value) {
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      return md.digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }

  static String base64Url(byte[] data) {
    StringBuilder out = new StringBuilder(((data.length + 2) / 3) * 4);
    int i = 0;
    while (i + 3 <= data.length) {
      int n = ((data[i] & 0xFF) << 16) | ((data[i + 1] & 0xFF) << 8) | (data[i + 2] & 0xFF);
      out.append(BASE64URL[(n >>> 18) & 0x3F]);
      out.append(BASE64URL[(n >>> 12) & 0x3F]);
      out.append(BASE64URL[(n >>> 6) & 0x3F]);
      out.append(BASE64URL[n & 0x3F]);
      i += 3;
    }
    int rem = data.length - i;
    if (rem == 1) {
      int n = (data[i] & 0xFF) << 16;
      out.append(BASE64URL[(n >>> 18) & 0x3F]);
      out.append(BASE64URL[(n >>> 12) & 0x3F]);
    } else if (rem == 2) {
      int n = ((data[i] & 0xFF) << 16) | ((data[i + 1] & 0xFF) << 8);
      out.append(BASE64URL[(n >>> 18) & 0x3F]);
      out.append(BASE64URL[(n >>> 12) & 0x3F]);
      out.append(BASE64URL[(n >>> 6) & 0x3F]);
    }
    return out.toString();
  }

  static String formatIsoUtc(long epochMs) {
    SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
    fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
    return fmt.format(new Date(epochMs));
  }

  private static String safeKey(String value) {
    return value == null ? "unknown" : value;
  }
}
