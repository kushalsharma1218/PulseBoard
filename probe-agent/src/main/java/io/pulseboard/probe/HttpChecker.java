package io.pulseboard.probe;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import io.pulseboard.net.HeaderRules;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.util.Timeout;

/**
 * Executes one HTTP check and never throws for target problems.
 *
 * <p>SSRF defence: the address filter runs inside the DNS resolver, so the IPs that were validated
 * are exactly the IPs the connection is made to (no resolve-then-reconnect gap for DNS rebinding).
 * Redirects reuse the same client, so every hop is resolved and filtered too.
 *
 * <p>Each check has a hard deadline: the socket timeout only limits the wait between bytes, so a server that
 * trickles its response could otherwise hold a check open far longer than the timeout.
 */
public class HttpChecker {

    static final int DEFAULT_TIMEOUT_MS = 10_000;
    static final int MAX_TIMEOUT_MS = 30_000;
    static final int MAX_BODY_BYTES = 1024 * 1024;

    private final CloseableHttpClient client;
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "check-deadline");
        t.setDaemon(true);
        return t;
    });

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
        String problem = HeaderRules.problem(spec.headers());
        if (problem != null) return CheckOutcome.down(0, 0, problem);
        int timeout = Math.min(spec.timeoutMs() <= 0 ? DEFAULT_TIMEOUT_MS : spec.timeoutMs(), MAX_TIMEOUT_MS);
        HttpUriRequestBase req;
        try {
            req = new HttpUriRequestBase(spec.method(), java.net.URI.create(spec.url()));
        } catch (RuntimeException e) {
            return CheckOutcome.down(0, elapsedMs(start), describe(e));
        }
        spec.headers().forEach(h -> req.addHeader(h.name(), h.value() == null ? "" : h.value()));
        req.setConfig(RequestConfig.custom()
                .setConnectionRequestTimeout(Timeout.ofMilliseconds(timeout))
                .setConnectTimeout(Timeout.ofMilliseconds(timeout))
                .setResponseTimeout(Timeout.ofMilliseconds(timeout))
                // Headers often carry credentials; following a redirect could hand them to another host.
                .setRedirectsEnabled(spec.headers().isEmpty())
                .setMaxRedirects(3)
                .build());
        var deadline = watchdog.schedule(req::cancel, timeout, TimeUnit.MILLISECONDS);
        try (ClassicHttpResponse resp = client.executeOpen(null, req, null)) {
            int code = resp.getCode();
            long ms = elapsedMs(start);
            if (code != spec.expectedStatus()) return CheckOutcome.down(code, ms, "unexpected status " + code);
            if (spec.slowAfterMs() > 0 && ms > spec.slowAfterMs()) {
                return CheckOutcome.down(code, ms, "slow response: " + ms + " ms, limit " + spec.slowAfterMs() + " ms");
            }
            if (!spec.bodyContains().isBlank() && !bodyContains(resp.getEntity(), spec.bodyContains())) {
                return CheckOutcome.down(code, ms, "response did not contain the expected text");
            }
            // Without a body check the body is never downloaded; closing the response drops the connection.
            return new CheckOutcome(true, code, ms, "");
        } catch (Exception e) {
            String error = req.isCancelled() ? "no complete response within " + timeout + " ms" : describe(e);
            return CheckOutcome.down(0, elapsedMs(start), error);
        } finally {
            deadline.cancel(false);
        }
    }

    private static boolean bodyContains(HttpEntity entity, String expected) throws IOException {
        if (entity == null) return false;
        Charset charset = StandardCharsets.UTF_8;
        try {
            ContentType type = ContentType.parseLenient(entity.getContentType());
            if (type != null && type.getCharset() != null) charset = type.getCharset();
        } catch (RuntimeException ignored) {
            // an unknown charset falls back to UTF-8
        }
        try (InputStream in = entity.getContent()) {
            byte[] body = in.readNBytes(MAX_BODY_BYTES);
            return new String(body, charset).contains(expected);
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
