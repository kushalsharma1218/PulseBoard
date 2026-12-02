package io.pulseboard.monitor;

import io.pulseboard.net.AddressPolicy;
import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * SSRF guard. Static (no DNS) checks run at monitor creation; the probe agent must additionally
 * resolve the host and re-check the resulting IPs at request time to defeat DNS rebinding.
 */
public final class UrlPolicy {

    private static final Pattern DOTTED_QUAD = Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$");
    private static final Pattern NUMERIC_LIKE = Pattern.compile("^[0-9a-fx.]+$");

    private UrlPolicy() {}

    public static boolean isSafe(String url) {
        try {
            URI u = URI.create(url);
            String scheme = u.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) return false;
            if (u.getUserInfo() != null) return false;
            String host = u.getHost();
            if (host == null || host.isBlank()) return false;
            host = host.toLowerCase(Locale.ROOT).replaceAll("\\.+$", "");
            if (host.isEmpty()) return false;
            if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
            return host.contains(":") ? isPublicLiteral(host) : isSafeName(host);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Checks an already-resolved address (use at probe time for every resolved IP). */
    public static boolean isPublicAddress(InetAddress a) {
        return AddressPolicy.isPublic(a);
    }

    private static boolean isSafeName(String host) {
        var m = DOTTED_QUAD.matcher(host);
        if (m.matches()) {
            for (int i = 1; i <= 4; i++) if (Integer.parseInt(m.group(i)) > 255) return false;
            return isPublicLiteral(host);
        }
        if (NUMERIC_LIKE.matcher(host).matches()) return false; // decimal/hex/short IPv4 forms
        return !(host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local")
                || host.endsWith(".internal") || host.endsWith(".localdomain") || host.endsWith(".lan"));
    }

    private static boolean isPublicLiteral(String literal) {
        try {
            return isPublicAddress(InetAddress.getByName(literal)); // literal only: no DNS lookup
        } catch (Exception e) {
            return false;
        }
    }
}
