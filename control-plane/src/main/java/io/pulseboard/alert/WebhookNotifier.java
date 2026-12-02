package io.pulseboard.alert;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.Callable;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Sends one alert. Resilience4j stack: Retry( CircuitBreaker( HTTP call ) ), so every real attempt is seen
 * by the breaker, and once it opens the retry stops immediately (CallNotPermittedException is not retried).
 */
@Component
public class WebhookNotifier {

    private final AlertProperties props;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final CircuitBreaker breaker;
    private final Retry retry;

    public WebhookNotifier(AlertProperties props) {
        this.props = props;
        this.breaker = CircuitBreaker.of("alert-webhook", CircuitBreakerConfig.custom()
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

    public CircuitBreaker circuitBreaker() { return breaker; }

    /** @throws CallNotPermittedException if the breaker is open (nothing was sent); other exceptions = failed. */
    public void deliver(OutboxMessage m) throws Exception {
        Callable<Void> call = () -> { post(m); return null; };
        Retry.decorateCallable(retry, CircuitBreaker.decorateCallable(breaker, call)).call();
    }

    private void post(OutboxMessage m) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(props.webhookUrl()))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", m.id().toString())
                .header("X-Pulseboard-Signature", "sha256=" + sign(m.payload()))
                .POST(HttpRequest.BodyPublishers.ofString(m.payload(), StandardCharsets.UTF_8))
                .build();
        HttpResponse<Void> resp = http.send(req, HttpResponse.BodyHandlers.discarding());
        if (resp.statusCode() / 100 != 2) throw new IOException("webhook returned " + resp.statusCode());
    }

    private String sign(String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(props.webhookSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
