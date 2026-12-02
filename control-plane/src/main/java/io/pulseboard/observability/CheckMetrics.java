package io.pulseboard.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.pulseboard.scheduler.ProbeProperties;
import java.time.Duration;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Check metrics. Labels are deliberately bounded: region is only used verbatim when it is a configured
 * probe region (monitor regions are user input), and there is never a per-monitor label.
 */
@Component
public class CheckMetrics {

    static final String OTHER = "other";

    private final MeterRegistry registry;
    private final Set<String> knownRegions;

    public CheckMetrics(MeterRegistry registry, ProbeProperties probes) {
        this.registry = registry;
        this.knownRegions = Set.copyOf(probes.endpoints().keySet());
        registry.counter("pulseboard.checks.stale");   // present at 0 so alerts on it never see "no data"
    }

    public void recordCheck(String region, boolean up, long latencyMs) {
        String r = knownRegions.contains(region) ? region : OTHER;
        registry.counter("pulseboard.checks", "region", r, "result", up ? "up" : "down").increment();
        Timer.builder("pulseboard.check.latency").tag("region", r)
                .publishPercentileHistogram().minimumExpectedValue(Duration.ofMillis(5))
                .maximumExpectedValue(Duration.ofSeconds(30))
                .register(registry).record(Duration.ofMillis(Math.max(0, latencyMs)));
    }

    public void recordStaleDrop() {
        registry.counter("pulseboard.checks.stale").increment();
    }
}
