package io.pulseboard.history;

import static org.assertj.core.api.Assertions.assertThat;

import io.pulseboard.AbstractIT;
import io.pulseboard.scheduler.CheckResult;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class ResultStoreIT extends AbstractIT {

    @Autowired ResultStore store;

    private static CheckResult r(UUID id, String region, String ts, long latency) {
        return new CheckResult(id, region, true, 200, latency, "", Instant.parse(ts));
    }

    @Test
    void rangeQueryReturnsNewestFirstAcrossDayBoundary() {
        UUID id = UUID.randomUUID();
        store.save(r(id, "us-east", "2026-12-01T23:59:50Z", 1));
        store.save(r(id, "us-east", "2026-12-02T00:00:10Z", 2));
        store.save(r(id, "us-east", "2026-12-02T00:00:40Z", 3));

        var out = store.history(id, Instant.parse("2026-12-01T00:00:00Z"), Instant.parse("2026-12-02T12:00:00Z"), 100);

        assertThat(out).extracting(CheckResult::latencyMs).containsExactly(3L, 2L, 1L);
    }

    @Test
    void rangeExcludesResultsOutsideBounds() {
        UUID id = UUID.randomUUID();
        store.save(r(id, "us-east", "2026-12-02T10:00:00Z", 1));
        store.save(r(id, "us-east", "2026-12-02T11:00:00Z", 2));
        store.save(r(id, "us-east", "2026-12-02T12:00:00Z", 3));

        var out = store.history(id, Instant.parse("2026-12-02T10:30:00Z"), Instant.parse("2026-12-02T11:30:00Z"), 100);

        assertThat(out).extracting(CheckResult::latencyMs).containsExactly(2L);
    }

    @Test
    void limitIsRespectedAndKeepsNewest() {
        UUID id = UUID.randomUUID();
        for (int i = 0; i < 10; i++) store.save(r(id, "us-east", "2026-12-02T10:00:0" + i + "Z", i));

        var out = store.history(id, Instant.parse("2026-12-02T00:00:00Z"), Instant.parse("2026-12-02T23:00:00Z"), 3);

        assertThat(out).extracting(CheckResult::latencyMs).containsExactly(9L, 8L, 7L);
    }

    @Test
    void duplicateDeliveryOverwritesInsteadOfDuplicating() {
        UUID id = UUID.randomUUID();
        CheckResult once = r(id, "us-east", "2026-12-02T10:00:00Z", 5);
        store.save(once);
        store.save(once);
        store.save(once);

        var out = store.history(id, Instant.parse("2026-12-02T00:00:00Z"), Instant.parse("2026-12-02T23:00:00Z"), 100);

        assertThat(out).containsExactly(once);
    }

    @Test
    void sameInstantFromDifferentRegionsAreBothKept() {
        UUID id = UUID.randomUUID();
        store.save(r(id, "us-east", "2026-12-02T10:00:00Z", 1));
        store.save(r(id, "eu-west", "2026-12-02T10:00:00Z", 2));

        var out = store.history(id, Instant.parse("2026-12-02T00:00:00Z"), Instant.parse("2026-12-02T23:00:00Z"), 100);

        assertThat(out).extracting(CheckResult::region).containsExactly("eu-west", "us-east");
    }

    @Test
    void failureDetailsRoundTrip() {
        UUID id = UUID.randomUUID();
        var down = new CheckResult(id, "us-east", false, 503, 77, "unexpected status 503",
                Instant.parse("2026-12-02T10:00:00Z"));
        store.save(down);

        List<CheckResult> out = store.history(id, Instant.parse("2026-12-02T00:00:00Z"),
                Instant.parse("2026-12-02T23:00:00Z"), 10);

        assertThat(out).containsExactly(down);
    }
}
