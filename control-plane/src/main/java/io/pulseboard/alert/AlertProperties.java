package io.pulseboard.alert;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Alert delivery settings. The webhook URL is operator-configured on purpose (not user-supplied), so
 * monitors cannot be used to make the server call arbitrary URLs.
 *
 * @param webhookUrl           where alerts are POSTed; blank disables alerting (nothing is enqueued)
 * @param webhookSecret        HMAC-SHA256 key for the X-Pulseboard-Signature header
 * @param maxAttempts          delivery attempts before a row is dead-lettered (status FAILED)
 * @param retryAttempts        immediate in-process tries per delivery attempt (Resilience4j Retry)
 * @param retryWaitMillis      wait between those tries
 * @param circuitMinimumCalls  calls before the breaker may open
 * @param circuitOpenSeconds   how long the breaker stays open before probing again
 * @param batchSize            rows claimed per relay run
 * @param leaseSeconds         a claimed row is invisible to other relays for this long
 */
@ConfigurationProperties("pulseboard.alerts")
public record AlertProperties(String webhookUrl, String webhookSecret, int maxAttempts, int retryAttempts,
                              long retryWaitMillis, int circuitMinimumCalls, int circuitOpenSeconds,
                              int batchSize, int leaseSeconds) {

    public AlertProperties {
        webhookUrl = webhookUrl == null ? "" : webhookUrl.trim();
        webhookSecret = webhookSecret == null ? "" : webhookSecret;
        if (maxAttempts <= 0) maxAttempts = 10;
        if (retryAttempts <= 0) retryAttempts = 3;
        if (retryWaitMillis <= 0) retryWaitMillis = 200;
        if (circuitMinimumCalls <= 0) circuitMinimumCalls = 5;
        if (circuitOpenSeconds <= 0) circuitOpenSeconds = 30;
        if (batchSize <= 0) batchSize = 20;
        if (leaseSeconds <= 0) leaseSeconds = 60;
    }

    public boolean enabled() { return !webhookUrl.isBlank(); }
}
