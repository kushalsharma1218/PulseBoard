package io.pulseboard.probe;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class AgentMetricsTest {

    private final AgentMetrics metrics = new AgentMetrics("eu-west");
    private MetricsServer server;

    @AfterEach
    void stop() { if (server != null) server.stop(); }

    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void servesPrometheusTextWithRegionAndResultLabelsOnly() throws Exception {
        metrics.record(true, 25);
        metrics.record(false, 900);
        server = new MetricsServer(0, metrics);
        HttpResponse<String> r = get("/metrics");
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.headers().firstValue("Content-Type").orElse("")).startsWith("text/plain");
        assertThat(r.body())
                .contains("pulseboard_probe_checks_total{region=\"eu-west\",result=\"up\"} 1.0")
                .contains("pulseboard_probe_checks_total{region=\"eu-west\",result=\"down\"} 1.0")
                .contains("pulseboard_probe_check_duration_seconds_count{region=\"eu-west\"} 2");
    }

    @Test
    void healthzIsOkAndOtherPathsAreNotFound() throws Exception {
        server = new MetricsServer(0, metrics);
        assertThat(get("/healthz").statusCode()).isEqualTo(200);
        assertThat(get("/anything-else").statusCode()).isEqualTo(404);
    }

    @Test
    void portZeroInConfigMeansDisabledInApplicationWiring() {
        assertThat(MetricsServer.enabled(-1)).isFalse();
        assertThat(MetricsServer.enabled(9091)).isTrue();
    }
}
