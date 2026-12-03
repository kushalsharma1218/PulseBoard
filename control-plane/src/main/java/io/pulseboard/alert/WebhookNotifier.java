package io.pulseboard.alert;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.pulseboard.net.AddressPolicy;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.util.Timeout;
import org.springframework.stereotype.Component;

/**
 * Sends one alert. Resilience4j stack: Retry( CircuitBreaker( HTTP call ) ), so every real attempt is seen
 * by the breaker, and once it opens the retry stops immediately (CallNotPermittedException is not retried).
 *
 * <p>Each destination has its own breaker, so a user whose endpoint is down only delays their own alerts.
 * User webhooks go through a client whose DNS resolver rejects private, loopback and metadata addresses:
 * the IPs that were checked are the ones connected to, which also covers DNS rebinding. Redirects are never
 * followed.
 */
@Component
public class WebhookNotifier {

    /** Where one alert goes. {@code untrusted} means the URL came from a user. */
    public record Target(String key, String url, String secret, boolean untrusted) {}

    static final String OPERATOR_KEY = "alert-webhook";

    private final CloseableHttpClient trusted;
    private final CloseableHttpClient untrusted;
    private final CircuitBreakerRegistry breakers;
    private final Retry retry;
    private final long deadlineMillis;
    /** Aborts requests that run past their deadline. Socket timeouts alone only limit the gap between bytes. */
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "alert-webhook-deadline");
        t.setDaemon(true);
        return t;
    });

    public WebhookNotifier(AlertProperties props) {
        this.deadlineMillis = props.deliveryTimeoutSeconds() * 1000L;
        this.trusted = client(false);
        this.untrusted = client(!props.allowPrivateWebhooks());
        this.breakers = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(Math.max(10, props.circuitMinimumCalls()))
                .minimumNumberOfCalls(props.circuitMinimumCalls())
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(props.circuitOpenSeconds()))
                .permittedNumberOfCallsInHalfOpenState(1)
                .build());
        this.retry = Retry.of("alert-webhook", RetryConfig.custom()
                .maxAttempts(props.retryAttempts())
                .waitDuration(Duration.ofMillis(props.retryWaitMillis()))
                .retryOnException(t -> !(t instanceof CallNotPermittedException))
                .build());
    }

    /** The operator webhook's breaker. */
    public CircuitBreaker circuitBreaker() { return breakers.circuitBreaker(OPERATOR_KEY); }

    public CircuitBreaker circuitBreaker(String key) { return breakers.circuitBreaker(key); }

    /** @throws CallNotPermittedException if the breaker is open (nothing was sent); other exceptions = failed. */
    public void deliver(OutboxMessage m, Target t) throws Exception {
        Callable<Void> call = () -> { post(m, t); return null; };
        Retry.decorateCallable(retry, CircuitBreaker.decorateCallable(breakers.circuitBreaker(t.key()), call)).call();
    }

    private void post(OutboxMessage m, Target t) throws IOException {
        HttpPost req = new HttpPost(t.url());
        req.setHeader("Idempotency-Key", m.id().toString());
        req.setHeader("X-Pulseboard-Signature", "sha256=" + sign(t.secret(), m.payload()));
        req.setEntity(new StringEntity(m.payload(), ContentType.APPLICATION_JSON));
        CloseableHttpClient client = t.untrusted() ? untrusted : trusted;
        ScheduledFuture<?> deadline = watchdog.schedule(req::cancel, deadlineMillis, TimeUnit.MILLISECONDS);
        // executeOpen + close: the response body is never read.
        try (ClassicHttpResponse resp = client.executeOpen(null, req, null)) {
            if (resp.getCode() / 100 != 2) throw new IOException("webhook returned " + resp.getCode());
        } catch (IOException e) {
            if (req.isCancelled()) throw new IOException("webhook did not answer within " + deadlineMillis + " ms");
            throw e;
        } finally {
            deadline.cancel(false);
        }
    }

    private static CloseableHttpClient client(boolean publicOnly) {
        var dns = new SystemDefaultDnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                InetAddress[] all = super.resolve(host);
                if (publicOnly) {
                    for (InetAddress a : all) {
                        if (!AddressPolicy.isPublic(a)) throw new UnknownHostException("blocked address for host " + host);
                    }
                }
                return all;
            }
        };
        return HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDnsResolver(dns)
                        .setDefaultConnectionConfig(ConnectionConfig.custom()
                                .setConnectTimeout(Timeout.ofSeconds(5)).setSocketTimeout(Timeout.ofSeconds(10)).build())
                        .setMaxConnTotal(50).setMaxConnPerRoute(5).build())
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setConnectionRequestTimeout(Timeout.ofSeconds(5))
                        .setResponseTimeout(Timeout.ofSeconds(10))
                        .setRedirectsEnabled(false).build())
                .setUserAgent("Pulseboard-Alerts/1.0")
                .disableRedirectHandling()
                .disableCookieManagement()
                .disableAutomaticRetries()
                .build();
    }

    private static String sign(String secret, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
