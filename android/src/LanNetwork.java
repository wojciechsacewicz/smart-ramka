package app.smartramka;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Locale;

final class LanNetwork {
  private LanNetwork() {}

  static boolean isPrivateIpv4(InetAddress address) {
    if (!(address instanceof Inet4Address)) return false;
    byte[] raw = address.getAddress();
    if (raw == null || raw.length != 4) return false;
    int b0 = raw[0] & 0xFF;
    int b1 = raw[1] & 0xFF;
    if (b0 == 10) return true;
    if (b0 == 172 && b1 >= 16 && b1 <= 31) return true;
    return b0 == 192 && b1 == 168;
  }

  static boolean isLoopbackIpv4(InetAddress address) {
    if (!(address instanceof Inet4Address)) return false;
    byte[] raw = address.getAddress();
    return raw != null && raw.length == 4 && (raw[0] & 0xFF) == 127;
  }

  static boolean isPreferredWifiName(String name) {
    if (name == null) return false;
    String lower = name.toLowerCase(Locale.US);
    return lower.startsWith("wlan") || lower.startsWith("wifi")
        || lower.startsWith("swlan") || lower.startsWith("mlan")
        || lower.startsWith("tiwlan");
  }

  static boolean isDisallowedInterfaceName(String name) {
    if (name == null) return true;
    String lower = name.toLowerCase(Locale.US);
    return lower.startsWith("lo") || lower.startsWith("rmnet")
        || lower.startsWith("ccmni") || lower.startsWith("tun")
        || lower.startsWith("tap") || lower.startsWith("ppp")
        || lower.startsWith("ipsec") || lower.startsWith("v4-")
        || lower.startsWith("dummy") || lower.startsWith("usb")
        || lower.startsWith("rndis") || lower.startsWith("bt-");
  }

  static boolean isWifiConnected(Context context) {
    if (context == null) return false;
    try {
      ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
      if (cm == null) return false;
      Network active = cm.getActiveNetwork();
      if (active != null) {
        NetworkCapabilities caps = cm.getNetworkCapabilities(active);
        if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
          return true;
        }
      }
      @SuppressWarnings("deprecation")
      NetworkInfo wifi = cm.getNetworkInfo(ConnectivityManager.TYPE_WIFI);
      return wifi != null && wifi.isConnected();
    } catch (Throwable ignored) {
      return false;
    }
  }

  static String resolvePrivateWifiIp(Context context) {
    if (context != null && !isWifiConnected(context)) return null;
    try {
      Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
      if (ifaces == null) return null;
      String fallback = null;
      for (NetworkInterface nif : Collections.list(ifaces)) {
        if (!nif.isUp() || nif.isLoopback() || nif.isPointToPoint() || nif.isVirtual()) continue;
        String name = nif.getName();
        if (isDisallowedInterfaceName(name)) continue;
        for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
          if (!isPrivateIpv4(addr)) continue;
          if (isPreferredWifiName(name)) return addr.getHostAddress();
          if (fallback == null) fallback = addr.getHostAddress();
        }
      }
      return fallback;
    } catch (Exception ignored) {
      return null;
    }
  }

  static boolean isAllowedClient(InetAddress peer, InetAddress local, String expectedWifiIp, boolean allowLoopback) {
    if (peer == null || local == null) return false;
    if (allowLoopback && isLoopbackIpv4(peer) && isLoopbackIpv4(local)) return true;
    if (!isPrivateIpv4(peer) || !isPrivateIpv4(local)) return false;
    if (expectedWifiIp != null && !expectedWifiIp.equals(local.getHostAddress())) return false;
    return true;
  }
}
