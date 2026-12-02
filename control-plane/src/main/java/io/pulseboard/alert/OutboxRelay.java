package io.pulseboard.alert;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Delivers outbox rows at-least-once.
 *
 * <p>Claiming: one UPDATE ... FOR UPDATE SKIP LOCKED pushes next_attempt_at forward (a lease) and returns
 * the rows, so concurrent relays never get the same row and the HTTP call happens outside any transaction.
 * A relay that dies mid-send simply lets the lease expire and the row is redelivered; receivers dedupe on
 * the Idempotency-Key header.
 */
@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final JdbcTemplate jdbc;
    private final WebhookNotifier notifier;
    private final AlertProperties props;

    private final io.pulseboard.observability.AlertMetrics metrics;

    public OutboxRelay(JdbcTemplate jdbc, WebhookNotifier notifier, AlertProperties props,
                       io.pulseboard.observability.AlertMetrics metrics) {
        this.metrics = metrics;
        this.jdbc = jdbc;
        this.notifier = notifier;
        this.props = props;
    }

    @Scheduled(fixedDelayString = "${pulseboard.alerts.poll-millis:2000}")
    void poll() {
        try {
            runOnce();
        } catch (RuntimeException e) {
            log.error("outbox relay run failed", e);
        }
    }

    /** @return number of alerts delivered in this run. */
    public int runOnce() {
        if (!props.enabled()) return 0;
        int delivered = 0;
        for (OutboxMessage m : claim()) {
            try {
                notifier.deliver(m);
                jdbc.update("UPDATE alert_outbox SET status='SENT', sent_at=now(), last_error=NULL WHERE id=?", m.id());
                delivered++;
                metrics.sent();
            } catch (CallNotPermittedException e) {
                metrics.deferred();
                // Breaker open: nothing was sent, so this must not consume one of the row's attempts.
                jdbc.update("UPDATE alert_outbox SET next_attempt_at = now() + (? * interval '1 second'), "
                        + "last_error='circuit open' WHERE id=?", props.circuitOpenSeconds(), m.id());
            } catch (Exception e) {
                failed(m, e);
            }
        }
        return delivered;
    }

    private List<OutboxMessage> claim() {
        return jdbc.query("""
                UPDATE alert_outbox SET next_attempt_at = now() + (? * interval '1 second')
                WHERE id IN (SELECT id FROM alert_outbox
                             WHERE status = 'PENDING' AND next_attempt_at <= now()
                             ORDER BY created_at LIMIT ? FOR UPDATE SKIP LOCKED)
                RETURNING id, type, payload, attempts
                """,
                (rs, i) -> new OutboxMessage(rs.getObject("id", UUID.class), rs.getString("type"),
                        rs.getString("payload"), rs.getInt("attempts")),
                props.leaseSeconds(), props.batchSize());
    }

    private void failed(OutboxMessage m, Exception e) {
        int attempts = m.attempts() + 1;
        String error = truncate(e.getClass().getSimpleName() + ": " + e.getMessage());
        if (attempts >= props.maxAttempts()) {
            metrics.dead();
            log.error("alert {} dead-lettered after {} attempts: {}", m.id(), attempts, error);
            jdbc.update("UPDATE alert_outbox SET status='FAILED', attempts=?, last_error=? WHERE id=?",
                    attempts, error, m.id());
        } else {
            long backoffSeconds = Math.min(300L, 5L << Math.min(attempts - 1, 6));   // 5s,10s,20s ... cap 5min
            metrics.retry();
            log.warn("alert {} attempt {} failed, retry in {}s: {}", m.id(), attempts, backoffSeconds, error);
            jdbc.update("UPDATE alert_outbox SET attempts=?, last_error=?, "
                            + "next_attempt_at = now() + (? * interval '1 second') WHERE id=?",
                    attempts, error, backoffSeconds, m.id());
        }
    }

    private static String truncate(String s) { return s.length() > 500 ? s.substring(0, 500) : s; }
}
