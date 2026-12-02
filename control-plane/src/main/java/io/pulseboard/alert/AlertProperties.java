package io.pulseboard.alert;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Alert delivery settings.
 *
 * <p>There are two kinds of destination. The operator webhook comes from configuration and receives every
 * alert. Each user can also register a webhook of their own (see {@link WebhookSettingsController}) that
 * receives alerts for their monitors only. User webhooks are untrusted URLs, so they must be public https
 * addresses and every resolved IP is checked again when the alert is sent.
 *
 * @param webhookUrl            operator webhook; blank means no operator copy of alerts
 * @param webhookSecret         HMAC-SHA256 key for the operator webhook's X-Pulseboard-Signature header
 * @param allowPrivateWebhooks  lets user webhooks use http and private addresses; local development only
 * @param maxAttempts           delivery attempts before a row is dead-lettered (status FAILED)
 * @param retryAttempts         immediate in-process tries per delivery attempt (Resilience4j Retry)
 * @param retryWaitMillis       wait between those tries
 * @param circuitMinimumCalls   calls before a destination's breaker may open
 * @param circuitOpenSeconds    how long a breaker stays open before probing again
 * @param batchSize             rows claimed per relay run
 * @param leaseSeconds          a claimed row is invisible to other relays for this long
 */
@ConfigurationProperties("pulseboard.alerts")
public record AlertProperties(String webhookUrl, String webhookSecret, boolean allowPrivateWebhooks,
                              int maxAttempts, int retryAttempts, long retryWaitMillis,
                              int circuitMinimumCalls, int circuitOpenSeconds, int batchSize, int leaseSeconds) {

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

    public boolean operatorEnabled() { return !webhookUrl.isBlank(); }
}
