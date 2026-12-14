package app.smartramka;

import android.net.Uri;
import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * URL allowlist for Smart Ramka production origin and private LAN dev/update endpoints.
 */
final class DeviceAccess {
  static final String ORIGIN = Deployment.ORIGIN;

  static boolean allows(String value) {
    if (value == null) return false;
    Uri uri = Uri.parse(value);
    String host = uri.getHost();
    if (host == null || uri.getUserInfo() != null) return false;
    if ("https".equals(uri.getScheme()) && Uri.parse(ORIGIN).getHost().equals(host)
        && (uri.getPort() == -1 || uri.getPort() == 443)) {
      return true;
    }
    if (!Deployment.LAN_CONTROL || !"http".equals(uri.getScheme())
        || !host.matches("[0-9]{1,3}([.][0-9]{1,3}){3}")) return false;
    try {
      return InetAddress.getByName(host).isSiteLocalAddress();
    } catch (UnknownHostException ignored) {
      return false;
    }
  }
}
