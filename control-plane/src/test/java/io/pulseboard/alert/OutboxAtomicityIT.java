package io.pulseboard.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import io.pulseboard.AbstractIT;
import io.pulseboard.incident.IncidentEvent;
import io.pulseboard.incident.IncidentWriter;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;

/** The incident row and its outbox row are one unit: if the outbox write fails, the incident write rolls back. */
class OutboxAtomicityIT extends AbstractIT {

    @MockBean Outbox outbox;
    @Autowired IncidentWriter writer;
    @Autowired JdbcTemplate jdbc;

    @Test
    void failedOutboxWriteRollsBackTheIncident() {
        doThrow(new IllegalStateException("outbox down")).when(outbox).enqueue(any());
        UUID incident = UUID.randomUUID();
        Instant t = Instant.parse("2026-12-02T12:00:00Z");

        assertThatThrownBy(() -> writer.apply(
                new IncidentEvent(IncidentEvent.Type.OPEN, incident, UUID.randomUUID(), t, t)))
                .hasMessageContaining("outbox down");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM incidents WHERE id = ?", Integer.class, incident))
                .isZero();
    }
}
