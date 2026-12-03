package io.pulseboard.alert;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.pulseboard.observability.AlertMetrics;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
 *
 * <p>The claimed rows are sent in parallel on virtual threads, so a slow user endpoint holds up only its own
 * rows. The destination URL and secret are read at send time: a user who changes their webhook gets pending
 * alerts at the new address, and one who removes it gets nothing further (the row is CANCELLED).
 */
@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final JdbcTemplate jdbc;
    private final WebhookNotifier notifier;
    private final AlertProperties props;
    private final OwnerWebhooks ownerWebhooks;
    private final AlertMetrics metrics;

    public OutboxRelay(JdbcTemplate jdbc, WebhookNotifier notifier, AlertProperties props,
                       OwnerWebhooks ownerWebhooks, AlertMetrics metrics) {
        this.jdbc = jdbc;
        this.notifier = notifier;
        this.props = props;
        this.ownerWebhooks = ownerWebhooks;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${pulseboard.alerts.poll-millis:2000}")
    void poll() {
        try {
            runOnce();
        } catch (RuntimeException e) {
            log.error("outbox relay run failed", e);
        }
    }

    /**
     * Each delivery already has a hard deadline in {@link WebhookNotifier}. The batch gets one too, as a backstop,
     * so the relay always comes back for the next poll. Anything still running then is abandoned and its row is
     * retried when the lease runs out.
     *
     * @return number of alerts delivered in this run.
     */
    public int runOnce() {
        List<OutboxMessage> claimed = claim();
        if (claimed.isEmpty()) return 0;
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (OutboxMessage m : claimed) results.add(pool.submit(() -> handle(m)));
            long batchDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(props.maxDeliveryMillis() + 5_000);
            int delivered = 0;
            for (Future<Boolean> f : results) {
                try {
                    if (f.get(Math.max(0, batchDeadline - System.nanoTime()), TimeUnit.NANOSECONDS)) delivered++;
                } catch (TimeoutException e) {
                    f.cancel(true);
                    metrics.deferred();
                    log.warn("alert delivery still running at the batch deadline; it will be retried after its lease");
                } catch (ExecutionException e) {
                    log.error("alert delivery task failed", e.getCause());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return delivered;
        } finally {
            pool.shutdownNow();
        }
    }

    private boolean handle(OutboxMessage m) {
        Optional<WebhookNotifier.Target> target = target(m);
        if (target.isEmpty()) {
            jdbc.update("UPDATE alert_outbox SET status='CANCELLED', last_error='no webhook configured' WHERE id=?", m.id());
            return false;
        }
        try {
            notifier.deliver(m, target.get());
            jdbc.update("UPDATE alert_outbox SET status='SENT', sent_at=now(), last_error=NULL WHERE id=?", m.id());
            metrics.sent();
            return true;
        } catch (CallNotPermittedException e) {
            metrics.deferred();
            // Breaker open: nothing was sent, so this must not consume one of the row's attempts.
            jdbc.update("UPDATE alert_outbox SET next_attempt_at = now() + (? * interval '1 second'), "
                    + "last_error='circuit open' WHERE id=?", props.circuitOpenSeconds(), m.id());
        } catch (Exception e) {
            failed(m, e);
        }
        return false;
    }

    private Optional<WebhookNotifier.Target> target(OutboxMessage m) {
        if (m.destination() == OutboxMessage.Destination.OPERATOR) {
            return props.operatorEnabled()
                    ? Optional.of(new WebhookNotifier.Target(WebhookNotifier.OPERATOR_KEY, props.webhookUrl(),
                            props.webhookSecret(), false))
                    : Optional.empty();
        }
        return ownerWebhooks.find(m.ownerId())
                .map(w -> new WebhookNotifier.Target("owner:" + m.ownerId(), w.url(), w.secret(), true));
    }

    private List<OutboxMessage> claim() {
        return jdbc.query("""
                UPDATE alert_outbox SET next_attempt_at = now() + (? * interval '1 second')
                WHERE id IN (SELECT id FROM alert_outbox
                             WHERE status = 'PENDING' AND next_attempt_at <= now()
                             ORDER BY created_at LIMIT ? FOR UPDATE SKIP LOCKED)
                RETURNING id, type, payload, attempts, destination, owner_id
                """,
                (rs, i) -> new OutboxMessage(rs.getObject("id", UUID.class), rs.getString("type"),
                        rs.getString("payload"), rs.getInt("attempts"),
                        OutboxMessage.Destination.valueOf(rs.getString("destination")), rs.getString("owner_id")),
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
