package io.pulseboard.net;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Which custom request headers a check may send. The control plane checks them when a monitor is saved and the
 * probe agent checks them again before sending, so neither trusts the other.
 */
public final class HeaderRules {

    public static final int MAX_HEADERS = 10;
    public static final int MAX_VALUE_LENGTH = 4096;

    private static final Pattern NAME = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]{1,100}");

    /** Set by the HTTP client itself, or would change where or how the request is sent. */
    private static final Set<String> RESERVED = Set.of("host", "content-length", "transfer-encoding", "connection",
            "upgrade", "te", "trailer", "keep-alive", "proxy-authorization", "proxy-connection", "expect");

    /** Values are often credentials, so they never appear in toString (and so never in a log line). */
    public record Header(String name, String value) {
        @Override
        public String toString() { return name + ": ***"; }
    }

    private HeaderRules() {}

    /** Returns null when every header may be sent, otherwise a sentence saying what is wrong. */
    public static String problem(List<Header> headers) {
        if (headers.size() > MAX_HEADERS) return "at most " + MAX_HEADERS + " headers";
        Set<String> seen = new HashSet<>();
        for (Header h : headers) {
            String name = h.name() == null ? "" : h.name();
            if (!NAME.matcher(name).matches()) return "\"" + name + "\" is not a valid header name";
            String lower = name.toLowerCase(Locale.ROOT);
            if (RESERVED.contains(lower)) return "the " + name + " header cannot be set";
            if (!seen.add(lower)) return "the " + name + " header is listed twice";
            String v = h.value() == null ? "" : h.value();
            if (v.length() > MAX_VALUE_LENGTH) return "the " + name + " value is too long";
            if (v.chars().anyMatch(c -> c == '\r' || c == '\n' || c == 0)) {
                return "the " + name + " value cannot contain line breaks";
            }
        }
        return null;
    }
}
