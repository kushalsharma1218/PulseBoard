package io.pulseboard.history;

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
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class HistoryFlowIT extends AbstractIT {

    @Autowired ResultSink sink;       // Kafka publisher
    @Autowired ResultStore store;
    @Autowired MonitorRepository monitors;

    private UUID monitorOf(String owner) {
        Monitor m = new Monitor(UUID.randomUUID(), owner);
        m.apply(new MonitorRequest("m", "https://example.com", null, null, 30, List.of("us-east"), true));
        return monitors.save(m).getId();
    }

    @Test
    void kafkaMessageEndsUpInCassandra() {
        UUID id = UUID.randomUUID();
        Instant ts = Instant.now().minusSeconds(5);
        sink.accept(new CheckResult(id, "us-east", true, 200, 12, "", ts));

        Awaitility.await().atMost(Duration.ofSeconds(40)).untilAsserted(() ->
                assertThat(store.history(id, ts.minusSeconds(60), ts.plusSeconds(60), 10))
                        .extracting(CheckResult::latencyMs).containsExactly(12L));
    }

    @Test
    void poisonMessageDoesNotBlockLaterMessages() {
        // a non-JSON record on the same partition (same key) must be skipped, not stall the consumer
        UUID id = UUID.randomUUID();
        kafkaSendRaw(id.toString(), "this is not json");
        Instant ts = Instant.now().minusSeconds(5);
        sink.accept(new CheckResult(id, "us-east", true, 200, 99, "", ts));

        Awaitility.await().atMost(Duration.ofSeconds(40)).untilAsserted(() ->
                assertThat(store.history(id, ts.minusSeconds(60), ts.plusSeconds(60), 10))
                        .extracting(CheckResult::latencyMs).containsExactly(99L));
    }

    @Autowired org.springframework.kafka.core.KafkaTemplate<String, String> kafka;

    private void kafkaSendRaw(String key, String value) {
        try {
            kafka.send(io.pulseboard.results.ResultPublisher.TOPIC, key, value).get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void historyEndpointReturnsOwnersResultsNewestFirst() throws Exception {
        UUID id = monitorOf("alice");
        Instant now = Instant.now();
        store.save(new CheckResult(id, "us-east", true, 200, 1, "", now.minusSeconds(120)));
        store.save(new CheckResult(id, "us-east", false, 500, 2, "unexpected status 500", now.minusSeconds(60)));

        mvc.perform(get("/api/monitors/" + id + "/history").with(user("alice")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].latencyMs", is(2)))
                .andExpect(jsonPath("$[0].up", is(false)))
                .andExpect(jsonPath("$[1].latencyMs", is(1)));
    }

    @Test
    void historyOfSomeoneElsesMonitorIs404() throws Exception {
        UUID id = monitorOf("alice");
        mvc.perform(get("/api/monitors/" + id + "/history").with(user("bob"))).andExpect(status().isNotFound());
    }

    @Test
    void invalidRangeIs400() throws Exception {
        UUID id = monitorOf("alice");
        mvc.perform(get("/api/monitors/" + id + "/history")
                        .param("from", "2026-12-02T10:00:00Z").param("to", "2026-12-02T09:00:00Z").with(user("alice")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/monitors/" + id + "/history")
                        .param("from", "2026-01-01T00:00:00Z").param("to", "2026-12-02T09:00:00Z").with(user("alice")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/monitors/" + id + "/history").param("limit", "0").with(user("alice")))
                .andExpect(status().isBadRequest());
    }
}
