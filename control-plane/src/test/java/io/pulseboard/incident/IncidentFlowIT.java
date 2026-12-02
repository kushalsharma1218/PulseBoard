package io.pulseboard.incident;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.pulseboard.AbstractIT;
import io.pulseboard.monitor.Monitor;
import io.pulseboard.monitor.MonitorRepository;
import io.pulseboard.monitor.MonitorRequest;
import io.pulseboard.scheduler.CheckResult;
import io.pulseboard.scheduler.ResultSink;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/** Real Kafka + real Streams runtime: failures -> incident row OPEN -> recovery -> RESOLVED. */
@TestPropertySource(properties = "pulseboard.incidents.enabled=true")
class IncidentFlowIT extends AbstractIT {

    @DynamicPropertySource
    static void streamsState(DynamicPropertyRegistry r) throws Exception {
        r.add("pulseboard.incidents.state-dir", () -> {
            try { return Files.createTempDirectory("it-streams").toString(); } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    @Autowired ResultSink sink;
    @Autowired MonitorRepository monitors;
    @Autowired JdbcTemplate jdbc;

    private UUID monitor(String owner) {
        Monitor m = new Monitor(UUID.randomUUID(), owner);
        m.apply(new MonitorRequest("m", "https://example.com", null, null, 30, List.of("us-east"), true));
        return monitors.save(m).getId();
    }

    private void result(UUID id, boolean up, Instant at) {
        sink.accept(new CheckResult(id, "us-east", up, up ? 200 : 500, 5, up ? "" : "unexpected status 500", at));
    }

    private Map<String, Object> incident(UUID monitorId) {
        var rows = jdbc.queryForList("SELECT status, resolved_at FROM incidents WHERE monitor_id = ?", monitorId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Test
    void outageOpensAndRecoveryResolvesIncident() throws Exception {
        UUID id = monitor("alice");
        Instant now = Instant.now();
        result(id, false, now.minusSeconds(60));
        result(id, false, now.minusSeconds(40));
        assertThat(incident(id)).as("two failures are not enough").isNull();
        result(id, false, now.minusSeconds(20));

        Awaitility.await().atMost(Duration.ofSeconds(90)).untilAsserted(() ->
                assertThat(incident(id)).isNotNull().containsEntry("status", "OPEN"));

        mvc.perform(get("/api/monitors/" + id + "/incidents").with(user("alice")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].status", is("OPEN")));
        mvc.perform(get("/api/monitors/" + id + "/incidents").with(user("bob")))
                .andExpect(status().isNotFound());

        result(id, true, now);

        Awaitility.await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(incident(id)).containsEntry("status", "RESOLVED").doesNotContainEntry("resolved_at", null));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM incidents WHERE monitor_id = ?", Integer.class, id))
                .isEqualTo(1);
    }
}
