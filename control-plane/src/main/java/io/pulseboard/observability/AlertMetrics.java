package io.pulseboard.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** Alert delivery outcomes: sent, retry (will try again), dead (gave up), deferred (circuit open). */
@Component
public class AlertMetrics {

    private final Counter sent, retry, dead, deferred;

    public AlertMetrics(MeterRegistry registry) {
        sent = registry.counter("pulseboard.alerts", "outcome", "sent");
        retry = registry.counter("pulseboard.alerts", "outcome", "retry");
        dead = registry.counter("pulseboard.alerts", "outcome", "dead");
        deferred = registry.counter("pulseboard.alerts", "outcome", "deferred");
    }

    public void sent() { sent.increment(); }
    public void retry() { retry.increment(); }
    public void dead() { dead.increment(); }
    public void deferred() { deferred.increment(); }
}
