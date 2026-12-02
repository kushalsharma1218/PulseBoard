package io.pulseboard.incident;

import static org.assertj.core.api.Assertions.assertThat;

import io.pulseboard.AbstractIT;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class IncidentWriterIT extends AbstractIT {

    @Autowired IncidentWriter writer;
    @Autowired JdbcTemplate jdbc;

    private final Instant opened = Instant.parse("2026-12-02T12:00:00Z");
    private final Instant resolved = Instant.parse("2026-12-02T12:05:00Z");

    private String status(UUID id) {
        return jdbc.queryForObject("SELECT status FROM incidents WHERE id = ?", String.class, id);
    }

    private int count(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM incidents WHERE id = ?", Integer.class, id);
    }

    @Test
    void duplicateOpenIsIgnored() {
        UUID id = UUID.randomUUID(), m = UUID.randomUUID();
        var open = new IncidentEvent(IncidentEvent.Type.OPEN, id, m, opened, opened);
        writer.apply(open);
        writer.apply(open);
        assertThat(count(id)).isEqualTo(1);
        assertThat(status(id)).isEqualTo("OPEN");
    }

    @Test
    void openAfterResolveDoesNotReopen() {
        UUID id = UUID.randomUUID(), m = UUID.randomUUID();
        writer.apply(new IncidentEvent(IncidentEvent.Type.OPEN, id, m, opened, opened));
        writer.apply(new IncidentEvent(IncidentEvent.Type.RESOLVED, id, m, opened, resolved));
        writer.apply(new IncidentEvent(IncidentEvent.Type.OPEN, id, m, opened, opened)); // redelivery
        assertThat(status(id)).isEqualTo("RESOLVED");
        assertThat(count(id)).isEqualTo(1);
    }

    @Test
    void resolvedArrivingBeforeOpenStillProducesOneResolvedRow() {
        UUID id = UUID.randomUUID(), m = UUID.randomUUID();
        writer.apply(new IncidentEvent(IncidentEvent.Type.RESOLVED, id, m, opened, resolved));
        writer.apply(new IncidentEvent(IncidentEvent.Type.OPEN, id, m, opened, opened));
        assertThat(status(id)).isEqualTo("RESOLVED");
        assertThat(count(id)).isEqualTo(1);
    }
}
