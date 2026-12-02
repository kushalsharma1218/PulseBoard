package io.pulseboard.incident;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Read side of the incidents table, shared by REST and GraphQL. */
@Component
public class IncidentQueries {

    public record IncidentView(UUID id, String status, Instant openedAt, Instant resolvedAt) {}

    private final JdbcTemplate jdbc;

    public IncidentQueries(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** Newest first. Callers must already have checked that the monitor belongs to the caller. */
    public List<IncidentView> recent(UUID monitorId, int limit) {
        return jdbc.query("SELECT id, status, opened_at, resolved_at FROM incidents WHERE monitor_id = ? "
                        + "ORDER BY opened_at DESC LIMIT ?",
                (rs, i) -> new IncidentView(rs.getObject("id", UUID.class), rs.getString("status"),
                        rs.getTimestamp("opened_at").toInstant(),
                        rs.getTimestamp("resolved_at") == null ? null : rs.getTimestamp("resolved_at").toInstant()),
                monitorId, limit);
    }
}
