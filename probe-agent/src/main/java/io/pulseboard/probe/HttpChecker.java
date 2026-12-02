package io.pulseboard.probe;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.function.Predicate;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.util.Timeout;

/**
 * Executes one HTTP check and never throws for target problems.
 *
 * <p>SSRF defence: the address filter runs inside the DNS resolver, so the IPs that were validated
 * are exactly the IPs the connection is made to (no resolve-then-reconnect gap for DNS rebinding).
 * Redirects reuse the same client, so every hop is resolved and filtered too.
 */
public class HttpChecker {

    static final int DEFAULT_TIMEOUT_MS = 10_000;
    static final int MAX_TIMEOUT_MS = 30_000;

    private final CloseableHttpClient client;

    public HttpChecker(Predicate<InetAddress> allowedAddress) {
        var dns = new SystemDefaultDnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                InetAddress[] all = super.resolve(host);
                for (InetAddress a : all) {
                    if (!allowedAddress.test(a)) throw new UnknownHostException("blocked address for host " + host);
                }
                return all;
            }
        };
        this.client = HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDnsResolver(dns).setMaxConnTotal(200).setMaxConnPerRoute(20).build())
                .setUserAgent("Pulseboard-Probe/1.0")
                .disableCookieManagement()
                .disableAutomaticRetries()
                .build();
    }

    public CheckOutcome check(CheckSpec spec) {
        long start = System.nanoTime();
        int timeout = Math.min(spec.timeoutMs() <= 0 ? DEFAULT_TIMEOUT_MS : spec.timeoutMs(), MAX_TIMEOUT_MS);
        try {
            var req = new HttpUriRequestBase(spec.method(), java.net.URI.create(spec.url()));
            req.setConfig(RequestConfig.custom()
                    .setConnectionRequestTimeout(Timeout.ofMilliseconds(timeout))
                    .setConnectTimeout(Timeout.ofMilliseconds(timeout))
                    .setResponseTimeout(Timeout.ofMilliseconds(timeout))
                    .setMaxRedirects(3)
                    .build());
            // executeOpen + close: do not download the body, just read the status line.
            try (ClassicHttpResponse resp = client.executeOpen(null, req, null)) {
                int code = resp.getCode();
                long ms = elapsedMs(start);
                return code == spec.expectedStatus()
                        ? new CheckOutcome(true, code, ms, "")
                        : CheckOutcome.down(code, ms, "unexpected status " + code);
            }
        } catch (Exception e) {
            return CheckOutcome.down(0, elapsedMs(start), describe(e));
        }
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    private static String describe(Throwable e) {
        String msg = e.getMessage();
        return e.getClass().getSimpleName() + (msg == null ? "" : ": " + msg);
    }
}
