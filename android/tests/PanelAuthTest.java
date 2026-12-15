package app.smartramka;

import java.net.InetAddress;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public final class PanelAuthTest {
  private static int assertions;

  private static void check(boolean condition) {
    assertions++;
    if (!condition) throw new AssertionError("Assertion #" + assertions + " failed");
  }

  private static void expectAuthError(int expectedStatus, String expectedCode, ThrowingRun r) throws Exception {
    try {
      r.run();
      throw new AssertionError("Expected AuthException " + expectedStatus + "/" + expectedCode);
    } catch (PanelAuth.AuthException e) {
      check(e.status == expectedStatus);
      check(expectedCode.equals(e.code));
    }
  }

  private interface ThrowingRun {
    void run() throws Exception;
  }

  public static void main(String[] args) throws Exception {
    AtomicLong clock = new AtomicLong(1_700_000_000_000L);
    PanelAuth auth = new PanelAuth(clock::get);

    AtomicReference<PanelAuth.PairingSnapshot> lastEvent = new AtomicReference<PanelAuth.PairingSnapshot>();
    auth.setPairingListener(lastEvent::set);

    PanelAuth.PairingCreated created = auth.createPairing();
    check(created.id.length() == 22);
    check(created.secret.length() == 43);
    check(created.expiresAt == clock.get() + PanelAuth.PAIRING_TTL_MS);

    expectAuthError(409, "pairing_unavailable", () -> auth.claimPairing(created.id, "wrong", "192.168.1.5"));

    PanelAuth.ClaimResult claimed = auth.claimPairing(created.id, created.secret, "192.168.1.5");
    check(claimed.sessionToken.length() == 43);
    check(claimed.csrfToken.length() == 43);
    check(claimed.comparisonCode.matches("[0-9]{6}"));
    check(lastEvent.get() != null && "claimed".equals(lastEvent.get().status));

    // Single-use claim cannot be replayed.
    expectAuthError(409, "pairing_unavailable", () -> auth.claimPairing(created.id, created.secret, "192.168.1.5"));

    // Unapproved session works for polling but is blocked from settings/API.
    PanelAuth.SessionView pendingSession = auth.requireSession(claimed.sessionToken, false);
    check(!pendingSession.approved);
    expectAuthError(403, "approval_required", () -> auth.requireSession(claimed.sessionToken, true));

    // Physical approval enables session.
    check(auth.approvePairing(created.id));
    check(!auth.approvePairing(created.id));
    PanelAuth.SessionView approved = auth.requireSession(claimed.sessionToken, true);
    check(approved.approved);
    check(auth.activeApprovedSessionCount() == 1);

    // CSRF validation.
    auth.requireCsrf(approved, claimed.csrfToken);
    expectAuthError(403, "csrf_denied", () -> auth.requireCsrf(approved, null));
    expectAuthError(403, "csrf_denied", () -> auth.requireCsrf(approved, created.secret));

    // Backup physical confirmation state machine (single-use).
    PanelAuth.BackupActionView exp = auth.requestBackup(approved, PanelAuth.BackupKind.EXPORT, "backup.zip", 0L);
    check("pending".equals(exp.status));
    expectAuthError(403, "confirmation_required", () -> auth.consumeApprovedBackup(approved, PanelAuth.BackupKind.EXPORT));
    check(auth.approveBackup(exp.id));
    check("approved".equals(auth.getBackupStatus(approved, exp.id).status));
    expectAuthError(403, "confirmation_required", () -> auth.consumeApprovedBackup(approved, PanelAuth.BackupKind.RESTORE));
    PanelAuth.BackupActionView consumed = auth.consumeApprovedBackup(approved, PanelAuth.BackupKind.EXPORT);
    check("consumed".equals(consumed.status));
    expectAuthError(403, "confirmation_required", () -> auth.consumeApprovedBackup(approved, PanelAuth.BackupKind.EXPORT));

    // Session bounded TTL expiry (15 min hard cap).
    clock.addAndGet(PanelAuth.SESSION_TTL_MS + 1L);
    expectAuthError(401, "session_expired", () -> auth.requireSession(claimed.sessionToken, false));
    check(auth.activeApprovedSessionCount() == 0);

    // Pairing expiry before claim.
    PanelAuth.PairingCreated expiring = auth.createPairing();
    clock.addAndGet(PanelAuth.PAIRING_TTL_MS + 1L);
    expectAuthError(409, "pairing_unavailable", () -> auth.claimPairing(expiring.id, expiring.secret, "192.168.1.9"));

    // Rate limiting on claim attempts.
    for (int i = 0; i < PanelAuth.CLAIM_RATE_LIMIT; i++) {
      expectAuthError(409, "pairing_unavailable", () -> auth.claimPairing("bad", "bad", "192.168.1.50"));
    }
    expectAuthError(429, "rate_limited", () -> auth.claimPairing("bad", "bad", "192.168.1.50"));

    // Private RFC1918 IPv4 checks.
    check(LanNetwork.isPrivateIpv4(InetAddress.getByName("10.0.0.1")));
    check(LanNetwork.isPrivateIpv4(InetAddress.getByName("172.16.0.1")));
    check(LanNetwork.isPrivateIpv4(InetAddress.getByName("172.31.255.254")));
    check(LanNetwork.isPrivateIpv4(InetAddress.getByName("192.168.1.42")));
    check(!LanNetwork.isPrivateIpv4(InetAddress.getByName("172.15.0.1")));
    check(!LanNetwork.isPrivateIpv4(InetAddress.getByName("172.32.0.1")));
    check(!LanNetwork.isPrivateIpv4(InetAddress.getByName("100.64.0.1")));
    check(!LanNetwork.isPrivateIpv4(InetAddress.getByName("169.254.1.1")));
    check(!LanNetwork.isPrivateIpv4(InetAddress.getByName("8.8.8.8")));
    check(!LanNetwork.isPrivateIpv4(InetAddress.getByName("127.0.0.1")));
    check(!LanNetwork.isPrivateIpv4(InetAddress.getByName("::1")));

    check(LanNetwork.isAllowedClient(InetAddress.getByName("192.168.1.10"), InetAddress.getByName("192.168.1.42"), "192.168.1.42", false));
    check(!LanNetwork.isAllowedClient(InetAddress.getByName("8.8.8.8"), InetAddress.getByName("192.168.1.42"), "192.168.1.42", false));
    check(!LanNetwork.isAllowedClient(InetAddress.getByName("192.168.1.10"), InetAddress.getByName("10.0.0.2"), "192.168.1.42", false));
    check(LanNetwork.isAllowedClient(InetAddress.getByName("127.0.0.1"), InetAddress.getByName("127.0.0.1"), "127.0.0.1", true));

    System.out.println(assertions + " panel auth & network assertions passed");
  }
}
