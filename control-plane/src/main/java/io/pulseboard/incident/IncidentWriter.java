package io.pulseboard.incident;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.pulseboard.alert.Outbox;
import io.pulseboard.status.StatusPublisher;
import java.sql.Timestamp;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists incident events and, in the same transaction, queues the matching alert (transactional outbox).
 * Idempotent and order-tolerant because the topology is at-least-once: an alert is queued only when the
 * incident row actually changed, so redeliveries never produce duplicate alerts.
 */
@Component
public class IncidentWriter {

    private static final Logger log = LoggerFactory.getLogger(IncidentWriter.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final Outbox outbox;
    private final StatusPublisher statusPublisher;

    public IncidentWriter(JdbcTemplate jdbc, ObjectMapper mapper, Outbox outbox, StatusPublisher statusPublisher) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.outbox = outbox;
        this.statusPublisher = statusPublisher;
    }

    /** Transactional itself: the self-call to apply() below bypasses the proxy, so this method owns the tx. */
    @KafkaListener(topics = IncidentTopology.OUTPUT, groupId = "incident-writer")
    @Transactional
    public void onMessage(String json) {
        IncidentEvent e;
        try {
            e = mapper.readValue(json, IncidentEvent.class);
        } catch (JsonProcessingException ex) {
            log.error("skipping malformed incident event: {}", json, ex);
            return;
        }
        apply(e);
    }

    /** Public + @Transactional so direct callers (tests, other beans) also get a transaction. */
    @Transactional
    public void apply(IncidentEvent e) {
        int changed;
        if (e.type() == IncidentEvent.Type.OPEN) {
            changed = jdbc.update("INSERT INTO incidents (id, monitor_id, status, opened_at) VALUES (?,?,'OPEN',?) "
                            + "ON CONFLICT (id) DO NOTHING",
                    e.incidentId(), e.monitorId(), Timestamp.from(e.openedAt()));
        } else {
            changed = jdbc.update("INSERT INTO incidents (id, monitor_id, status, opened_at, resolved_at) "
                            + "VALUES (?,?,'RESOLVED',?,?) "
                            + "ON CONFLICT (id) DO UPDATE SET status='RESOLVED', resolved_at=EXCLUDED.resolved_at "
                            + "WHERE incidents.status <> 'RESOLVED'",
                    e.incidentId(), e.monitorId(), Timestamp.from(e.openedAt()), Timestamp.from(e.at()));
        }
        if (changed > 0) {
            outbox.enqueue(e);
            statusPublisher.monitorChanged(e.monitorId());   // fires after commit
        }
    }
}
