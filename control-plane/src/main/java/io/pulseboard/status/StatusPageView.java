package io.pulseboard.status;

import java.time.Instant;
import java.util.List;

/** What the public sees. Deliberately has no URLs, owner ids or monitor ids. */
public record StatusPageView(String slug, String title, State overall, List<MonitorStatus> monitors,
                             Instant generatedAt) {

    public enum State { UP, DEGRADED, DOWN, UNKNOWN }

    public record MonitorStatus(String name, State state, Instant lastCheckedAt) {}

    /** DOWN beats DEGRADED beats UP; UNKNOWN only if nothing is known at all. */
    static State overall(List<MonitorStatus> monitors) {
        if (monitors.stream().anyMatch(m -> m.state() == State.DOWN)) return State.DOWN;
        if (monitors.stream().anyMatch(m -> m.state() == State.DEGRADED)) return State.DEGRADED;
        if (monitors.stream().allMatch(m -> m.state() == State.UNKNOWN)) return State.UNKNOWN;
        return State.UP;
    }
}
