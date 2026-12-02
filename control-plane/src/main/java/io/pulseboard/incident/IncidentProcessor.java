package io.pulseboard.incident;

import io.pulseboard.scheduler.CheckResult;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.apache.kafka.streams.processor.api.Processor;
import org.apache.kafka.streams.processor.api.ProcessorContext;
import org.apache.kafka.streams.processor.api.Record;
import org.apache.kafka.streams.state.KeyValueStore;

/**
 * Open: a windowed failure count reaches the threshold and no incident is open.
 * Resolve: a result arrives, an incident is open, and every region that reported recently is up.
 */
class IncidentProcessor implements Processor<String, Signal, String, IncidentEvent> {

    static final String STORE = "incident-state";

    private final IncidentProperties props;
    private ProcessorContext<String, IncidentEvent> ctx;
    private KeyValueStore<String, IncidentState> store;

    IncidentProcessor(IncidentProperties props) { this.props = props; }

    @Override
    public void init(ProcessorContext<String, IncidentEvent> context) {
        this.ctx = context;
        this.store = context.getStateStore(STORE);
    }

    @Override
    public void process(Record<String, Signal> record) {
        String key = record.key();
        Signal s = record.value();
        IncidentState state = store.get(key);
        if (state == null) state = IncidentState.empty();

        if (s.kind() == Signal.Kind.FAILURES) {
            if (!state.isOpen() && s.failures() >= props.failureThreshold()) {
                UUID id = UUID.randomUUID();
                state = state.opened(id, s.at());
                emit(record, new IncidentEvent(IncidentEvent.Type.OPEN, id, UUID.fromString(key), s.at(), s.at()));
            }
        } else {
            CheckResult r = s.result();
            state = state.withRegion(r.region(), new IncidentState.RegionState(r.up(), r.checkedAt()));
            if (state.isOpen() && allRecentRegionsUp(state, r.checkedAt())) {
                emit(record, new IncidentEvent(IncidentEvent.Type.RESOLVED, state.incidentId(), UUID.fromString(key),
                        state.openedAt(), r.checkedAt()));
                state = state.closed();
            }
        }
        store.put(key, state);
    }

    private boolean allRecentRegionsUp(IncidentState state, Instant now) {
        Instant cutoff = now.minus(Duration.ofSeconds(props.staleRegionSeconds()));
        return state.regions().values().stream().filter(rs -> !rs.at().isBefore(cutoff)).allMatch(rs -> rs.up());
    }

    private void emit(Record<String, Signal> in, IncidentEvent e) {
        ctx.forward(in.withValue(e));
    }
}
