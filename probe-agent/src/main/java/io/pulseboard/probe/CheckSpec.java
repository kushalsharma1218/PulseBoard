package io.pulseboard.probe;

import io.pulseboard.net.HeaderRules.Header;
import java.util.List;

/**
 * One check to run.
 *
 * @param headers      sent as given; when any are set, redirects are not followed
 * @param bodyContains when not blank, the first {@link HttpChecker#MAX_BODY_BYTES} of the body must contain it
 * @param slowAfterMs  when above 0, a response slower than this counts as down
 */
public record CheckSpec(String url, String method, int expectedStatus, int timeoutMs,
                        List<Header> headers, String bodyContains, int slowAfterMs) {

    public CheckSpec {
        headers = headers == null ? List.of() : List.copyOf(headers);
        bodyContains = bodyContains == null ? "" : bodyContains;
    }

    public CheckSpec(String url, String method, int expectedStatus, int timeoutMs) {
        this(url, method, expectedStatus, timeoutMs, List.of(), "", 0);
    }
}
