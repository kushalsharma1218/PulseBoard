package io.pulseboard.incident;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Per-monitor state. Open iff {@code incidentId != null}. {@code regions} = latest result per region. */
public record IncidentState(UUID incidentId, Instant openedAt, Map<String, RegionState> regions) {

    public record RegionState(boolean up, Instant at) {}

    public IncidentState {
        regions = regions == null ? Map.of() : Map.copyOf(regions);
    }

    static IncidentState empty() { return new IncidentState(null, null, Map.of()); }

    boolean isOpen() { return incidentId != null; }

    IncidentState withRegion(String region, RegionState s) {
        Map<String, RegionState> m = new HashMap<>(regions);
        m.put(region, s);
        return new IncidentState(incidentId, openedAt, m);
    }

    IncidentState opened(UUID id, Instant at) { return new IncidentState(id, at, regions); }

    IncidentState closed() { return new IncidentState(null, null, regions); }
}
