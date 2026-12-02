package io.pulseboard.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.tracing.Tracer;
import io.pulseboard.AbstractIT;
import io.pulseboard.monitor.Monitor;
import io.pulseboard.monitor.MonitorRepository;
import io.pulseboard.monitor.MonitorRequest;
import io.pulseboard.scheduler.CheckScheduler;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;

/** Metrics and probes live on a separate management port; the public API port never serves them. */
@AutoConfigureObservability   // Boot tests disable metric export by default
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.server.port=0")
class MetricsEndpointIT extends AbstractIT {

    @LocalServerPort int apiPort;
    @LocalManagementPort int mgmtPort;
    @Autowired CheckScheduler scheduler;
    @Autowired MonitorRepository repo;
    @Autowired Tracer tracer;

    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> get(int port, String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void prometheusExposesCheckMetricsWithoutMonitorIdentifiers() throws Exception {
        repo.deleteAll();
        Monitor m = new Monitor(UUID.randomUUID(), "owner");
        m.apply(new MonitorRequest("secret-name", "https://secret-host.example.com/path", null, null, 30,
                List.of("mars-1"), true));   // no agent for this region -> a down result, no network needed
        repo.save(m);
        scheduler.runOnce(Instant.parse("2026-12-02T13:00:05Z"));

        HttpResponse<String> r = get(mgmtPort, "/actuator/prometheus");
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.body()).contains("pulseboard_checks_total{")
                .contains("region=\"other\"").contains("result=\"down\"")
                .contains("pulseboard_alerts_total{").contains("pulseboard_outbox_rows{")
                .contains("pulseboard_status_subscribers");
        assertThat(r.body()).doesNotContain(m.getId().toString()).doesNotContain("secret-host")
                .doesNotContain("secret-name").doesNotContain("mars-1");
    }

    @Test
    void readinessAndLivenessProbesAreUpOnManagementPort() throws Exception {
        assertThat(get(mgmtPort, "/actuator/health/liveness").statusCode()).isEqualTo(200);
        HttpResponse<String> ready = get(mgmtPort, "/actuator/health/readiness");
        assertThat(ready.statusCode()).isEqualTo(200);
        assertThat(ready.body()).contains("UP");
    }

    @Test
    void publicApiPortDoesNotServeMetrics() throws Exception {
        assertThat(get(apiPort, "/actuator/prometheus").statusCode()).isIn(401, 403, 404);
        assertThat(get(apiPort, "/actuator/health").statusCode()).isIn(401, 403, 404);
    }

    @Test
    void tracerIsWiredForOpenTelemetry() {
        assertThat(tracer).isNotNull();
    }
}
