package io.pulseboard.status;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Tells every control-plane instance (via Redis pub/sub) that a monitor's state changed. Published only
 * after the DB transaction commits, so subscribers never rebuild a page from not-yet-visible data.
 * Live updates are best effort: a Redis failure is logged and never fails the incident write.
 */
@Component
public class StatusPublisher {

    public static final String CHANNEL = "pulseboard:status-updates";
    private static final Logger log = LoggerFactory.getLogger(StatusPublisher.class);

    private final StringRedisTemplate redis;

    public StatusPublisher(StringRedisTemplate redis) { this.redis = redis; }

    public void monitorChanged(UUID monitorId) {
        Runnable publish = () -> {
            try {
                redis.convertAndSend(CHANNEL, monitorId.toString());
            } catch (RuntimeException e) {
                log.warn("could not publish status update for {}", monitorId, e);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { publish.run(); }
            });
        } else {
            publish.run();
        }
    }
}
