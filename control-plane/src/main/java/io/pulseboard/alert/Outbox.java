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

    public Outbox(JdbcTemplate jdbc, ObjectMapper mapper, AlertProperties props) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.props = props;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(IncidentEvent e) {
        if (!props.enabled()) return;
        String type = e.type() == IncidentEvent.Type.OPEN ? "incident.opened" : "incident.resolved";
        jdbc.update("INSERT INTO alert_outbox (id, incident_id, monitor_id, type, payload) VALUES (?,?,?,?,?) "
                        + "ON CONFLICT (incident_id, type) DO NOTHING",
                UUID.randomUUID(), e.incidentId(), e.monitorId(), type, payload(e, type));
    }

    private String payload(IncidentEvent e, String type) {
        List<Map<String, Object>> m = jdbc.queryForList("SELECT name, url FROM monitors WHERE id = ?", e.monitorId());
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
