package io.pulseboard.alert;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.pulseboard.incident.IncidentEvent;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Writes alert rows. Must run inside the caller's transaction so state change + alert commit together. */
@Component
public class Outbox {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final AlertProperties props;
    private final OwnerWebhooks ownerWebhooks;

    public Outbox(JdbcTemplate jdbc, ObjectMapper mapper, AlertProperties props, OwnerWebhooks ownerWebhooks) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.props = props;
        this.ownerWebhooks = ownerWebhooks;
    }

    /**
     * Adds one row for the operator webhook (if configured) and one for the monitor owner's webhook (if they
     * have registered one). Both rows carry the same payload.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(IncidentEvent e) {
        List<Map<String, Object>> monitor = jdbc.queryForList(
                "SELECT name, url, owner_id FROM monitors WHERE id = ?", e.monitorId());
        String owner = monitor.isEmpty() ? null : (String) monitor.get(0).get("owner_id");
        boolean toOwner = owner != null && ownerWebhooks.exists(owner);
        if (!props.operatorEnabled() && !toOwner) return;

        String type = e.type() == IncidentEvent.Type.OPEN ? "incident.opened" : "incident.resolved";
        String payload = payload(e, type, monitor);
        if (props.operatorEnabled()) insert(e, type, payload, OutboxMessage.Destination.OPERATOR, null);
        if (toOwner) insert(e, type, payload, OutboxMessage.Destination.OWNER, owner);
    }

    private void insert(IncidentEvent e, String type, String payload, OutboxMessage.Destination dest, String owner) {
        jdbc.update("INSERT INTO alert_outbox (id, incident_id, monitor_id, type, payload, destination, owner_id) "
                        + "VALUES (?,?,?,?,?,?,?) ON CONFLICT (incident_id, type, destination) DO NOTHING",
                UUID.randomUUID(), e.incidentId(), e.monitorId(), type, payload, dest.name(), owner);
    }

    private String payload(IncidentEvent e, String type, List<Map<String, Object>> m) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", type);
        body.put("incidentId", e.incidentId());
        body.put("monitorId", e.monitorId());
        body.put("monitorName", m.isEmpty() ? null : m.get(0).get("name"));
        body.put("monitorUrl", m.isEmpty() ? null : m.get(0).get("url"));
        body.put("openedAt", e.openedAt());
        body.put("at", e.at());
        try {
            return mapper.writeValueAsString(body);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("cannot serialize alert payload", ex);
        }
    }
}
