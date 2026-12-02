package io.pulseboard.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.pulseboard.scheduler.ProbeProperties;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CheckMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CheckMetrics metrics = new CheckMetrics(registry,
            new ProbeProperties(Map.of("us-east", "a:1", "eu-west", "b:2"), true, null));

    private double count(String region, String result) {
        var c = registry.find("pulseboard.checks").tag("region", region).tag("result", result).counter();
        return c == null ? 0 : c.count();
    }

    @Test
    void countsByConfiguredRegionAndResult() {
        metrics.recordCheck("us-east", true, 12);
        metrics.recordCheck("us-east", false, 3000);
        metrics.recordCheck("eu-west", true, 40);
        assertThat(count("us-east", "up")).isEqualTo(1);
        assertThat(count("us-east", "down")).isEqualTo(1);
        assertThat(count("eu-west", "up")).isEqualTo(1);
        assertThat(registry.find("pulseboard.check.latency").tag("region", "us-east").timer().count()).isEqualTo(2);
    }

    @Test
    void unknownRegionsCollapseIntoOneLabelSoUsersCannotExplodeCardinality() {
        for (int i = 0; i < 50; i++) metrics.recordCheck("user-made-up-" + i, false, 1);
        assertThat(count("other", "down")).isEqualTo(50);
        assertThat(registry.find("pulseboard.checks").counters())
                .extracting(c -> c.getId().getTag("region")).doesNotContain("user-made-up-0");
    }

    @Test
    void staleDropsAreCounted() {
        metrics.recordStaleDrop();
        assertThat(registry.get("pulseboard.checks.stale").counter().count()).isEqualTo(1);
    }
}
