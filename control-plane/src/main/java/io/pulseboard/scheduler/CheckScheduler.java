package io.pulseboard.scheduler;

import io.pulseboard.monitor.Monitor;
import io.pulseboard.monitor.MonitorRepository;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Every poll, for each enabled monitor and region, tries to take the lock for the current tick
 * (tick = epochSeconds / intervalSeconds). Only the winner probes; with several control-plane
 * instances this yields exactly one check per (monitor, region, tick).
 */
@Component
public class CheckScheduler {

    private static final Logger log = LoggerFactory.getLogger(CheckScheduler.class);

    private final MonitorRepository monitors;
    private final FencedLock lock;
    private final ProbeClient probes;
    private final ResultSink sink;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    private final io.pulseboard.observability.CheckMetrics metrics;

    public CheckScheduler(MonitorRepository monitors, FencedLock lock, ProbeClient probes, ResultSink sink,
                          io.pulseboard.observability.CheckMetrics metrics) {
        this.metrics = metrics;
        this.monitors = monitors;
        this.lock = lock;
        this.probes = probes;
        this.sink = sink;
    }

    @Scheduled(fixedDelayString = "${pulseboard.scheduler.poll-millis:5000}")
    void poll() {
        try {
            runOnce(Instant.now());
        } catch (RuntimeException e) {
            log.error("scheduler poll failed", e);
        }
    }

    /** @return number of checks this instance executed (lock won) in the given instant's tick. */
    public int runOnce(Instant now) {
        List<Callable<Boolean>> jobs = new ArrayList<>();
        for (Monitor m : monitors.findAllByEnabledTrue()) {
            long tick = now.getEpochSecond() / m.getIntervalSeconds();
            for (String region : m.regionList()) {
                jobs.add(() -> runIfWon(m, region, tick));
            }
        }
        int executed = 0;
        try {
            for (Future<Boolean> f : executor.invokeAll(jobs)) {
                try {
                    if (f.get()) executed++;
                } catch (java.util.concurrent.ExecutionException e) {
                    log.error("check job failed", e.getCause());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return executed;
    }

    private boolean runIfWon(Monitor m, String region, long tick) {
        String resource = m.getId() + ":" + region;
        var token = lock.tryAcquire(resource, Long.toString(tick), Duration.ofSeconds(m.getIntervalSeconds()));
        if (token.isEmpty()) return false;
        CheckResult result = probes.check(m, region);
        if (lock.commit(resource, token.get())) {
            metrics.recordCheck(region, result.up(), result.latencyMs());
            sink.accept(result);
        } else {
            metrics.recordStaleDrop();
            log.warn("dropping stale result for {} (token {} superseded)", resource, token.get());
        }
        return true;
    }

    @PreDestroy
    void shutdown() { executor.shutdownNow(); }
}
