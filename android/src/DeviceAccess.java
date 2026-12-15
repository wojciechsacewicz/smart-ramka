package app.smartramka;

import android.net.Uri;
import java.net.InetAddress;
import java.net.UnknownHostException;

final class DeviceAccess {
  static boolean allows(String value) {
    if (value == null || !Deployment.LAN_CONTROL) return false;
    Uri uri = Uri.parse(value);
    String host = uri.getHost();
    if (host == null || uri.getUserInfo() != null || !"http".equals(uri.getScheme())) return false;
    if (!isIpv4(host)) return false;
    try {
      return InetAddress.getByName(host).isSiteLocalAddress();
    } catch (UnknownHostException ignored) {
      return false;
    }
  }

  private static boolean isIpv4(String host) {
    String[] parts = host.split("\\.", -1);
    if (parts.length != 4) return false;
    for (String part : parts) {
      if (part.isEmpty() || part.length() > 3) return false;
      for (int i = 0; i < part.length(); i++) {
        char c = part.charAt(i);
        if (c < '0' || c > '9') return false;
      }
      if (Integer.parseInt(part) > 255) return false;
    }
    return true;
  }
}
