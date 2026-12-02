package io.pulseboard.probe;

import io.micrometer.core.instrument.Timer;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.time.Duration;

/** Per-agent Prometheus metrics. The only labels are this agent's own region and the result: no target URLs. */
public class AgentMetrics {

    private final PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
    private final String region;
    private final Timer duration;

    public AgentMetrics(String region) {
        this.region = region;
        this.duration = Timer.builder("pulseboard.probe.check.duration").tag("region", region)
                .publishPercentileHistogram().minimumExpectedValue(Duration.ofMillis(5))
                .maximumExpectedValue(Duration.ofSeconds(30)).register(registry);
        registry.counter("pulseboard.probe.checks", "region", region, "result", "up");
        registry.counter("pulseboard.probe.checks", "region", region, "result", "down");
    }

    public void record(boolean up, long latencyMs) {
        registry.counter("pulseboard.probe.checks", "region", region, "result", up ? "up" : "down").increment();
        duration.record(Duration.ofMillis(Math.max(0, latencyMs)));
    }

    public String scrape() { return registry.scrape(); }
}
