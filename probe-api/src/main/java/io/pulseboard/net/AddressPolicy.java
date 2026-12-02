package io.pulseboard.net;

import java.net.InetAddress;

/** Single source of truth for "is this resolved address safe to probe" (SSRF guard). */
public final class AddressPolicy {

    private AddressPolicy() {}

    public static boolean isPublic(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()
                || a.isSiteLocalAddress() || a.isMulticastAddress()) return false;
        byte[] b = a.getAddress();
        if (b.length == 4) {
            int o0 = b[0] & 0xff, o1 = b[1] & 0xff;
            if (o0 == 100 && o1 >= 64 && o1 <= 127) return false; // CGNAT 100.64/10
            if (o0 == 0) return false;
        } else if (b.length == 16) {
            if ((b[0] & 0xfe) == 0xfc) return false; // unique local fc00::/7
            if ((b[0] & 0xff) == 0x20 && (b[1] & 0xff) == 0x02) return false; // 6to4 2002::/16
            if ((b[0] & 0xff) == 0x00 && (b[1] & 0xff) == 0x64 && (b[2] & 0xff) == 0xff && (b[3] & 0xff) == 0x9b) {
                return false; // NAT64 64:ff9b::/96
            }
        }
        return true;
    }
}
