package io.pulseboard.status;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.pulseboard.AbstractIT;
import io.pulseboard.history.ResultStore;
import io.pulseboard.incident.IncidentEvent;
import io.pulseboard.incident.IncidentWriter;
import io.pulseboard.monitor.Monitor;
import io.pulseboard.monitor.MonitorRepository;
import io.pulseboard.monitor.MonitorRequest;
import io.pulseboard.scheduler.CheckResult;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@TestPropertySource(properties = {"pulseboard.status.cache-seconds=0", "pulseboard.status.max-subscribers-per-page=2"})
class StatusSseIT extends AbstractIT {

    @LocalServerPort int port;
    @Autowired MonitorRepository monitors;
    @Autowired ResultStore store;
    @Autowired IncidentWriter writer;
    @Autowired StatusStreams streams;
    @Autowired JdbcTemplate jdbc;

    /** A raw SSE client: collects every line the server sends. */
    static final class Client {
        final BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        final CompletableFuture<Void> done;
        volatile int statusCode;
        volatile java.util.stream.Stream<String> body;

        Client(HttpClient http, URI uri) {
            this.done = http.sendAsync(HttpRequest.newBuilder(uri).header("Accept", "text/event-stream").build(),
                            HttpResponse.BodyHandlers.ofLines())
                    .thenAccept(r -> {
                        statusCode = r.statusCode();
                        body = r.body();
                        try { body.forEach(lines::add); } catch (RuntimeException ignored) { /* closed by test */ }
                    });
        }

        /** Waits for a "status" event whose JSON satisfies the predicate. */
        JsonNode awaitStatus(java.util.function.Predicate<JsonNode> p, Duration timeout, com.fasterxml.jackson.databind.ObjectMapper m) throws Exception {
            long end = System.nanoTime() + timeout.toNanos();
            while (System.nanoTime() < end) {
                String line = lines.poll(100, TimeUnit.MILLISECONDS);
                if (line != null && line.startsWith("data:")) {
                    JsonNode n = m.readTree(line.substring(5).trim());
                    if (p.test(n)) return n;
                }
            }
            throw new AssertionError("no matching status event within " + timeout);
        }

        boolean sawLine(java.util.function.Predicate<String> p, Duration timeout) throws Exception {
            long end = System.nanoTime() + timeout.toNanos();
            while (System.nanoTime() < end) {
                String line = lines.poll(100, TimeUnit.MILLISECONDS);
                if (line != null && p.test(line)) return true;
            }
            return false;
        }

        void close() {
            var b = body;
            if (b != null) b.close();   // closing the stream drops the TCP connection
            done.cancel(true);
        }
    }

    private final HttpClient http = HttpClient.newHttpClient();

    private UUID monitor(String name) {
        Monitor m = new Monitor(UUID.randomUUID(), "alice");
        m.apply(new MonitorRequest(name, "https://example.com", null, null, 30, List.of("us-east"), true));
        return monitors.save(m).getId();
    }

    private String page(UUID... monitorIds) {
        String slug = "live-" + UUID.randomUUID().toString().substring(0, 8);
        UUID pageId = UUID.randomUUID();
        jdbc.update("INSERT INTO status_pages (id, slug, title, owner_id) VALUES (?,?,?,?)", pageId, slug, "Live", "alice");
        int pos = 0;
        for (UUID m : monitorIds) {
            jdbc.update("INSERT INTO status_page_monitors (page_id, monitor_id, position) VALUES (?,?,?)", pageId, m, pos++);
        }
        return slug;
    }

    private Client connect(String slug) {
        return new Client(http, URI.create("http://localhost:" + port + "/status/" + slug + "/stream"));
    }

    @Test
    void subscriberGetsSnapshotThenLiveUpdatesWithin2SecondsOfIncidentEvents() throws Exception {
        UUID m = monitor("API");
        String slug = page(m);
        store.save(new CheckResult(m, "us-east", true, 200, 5, "", Instant.now().minusSeconds(3)));
        Client c = connect(slug);
        try {
            JsonNode snapshot = c.awaitStatus(n -> true, Duration.ofSeconds(10), json);
            assertThat(snapshot.get("overall").asText()).isEqualTo("UP");

            Instant t = Instant.now();
            UUID incident = UUID.randomUUID();
            writer.apply(new IncidentEvent(IncidentEvent.Type.OPEN, incident, m, t, t));
            JsonNode down = c.awaitStatus(n -> n.get("overall").asText().equals("DOWN"), Duration.ofSeconds(2), json);
            assertThat(down.get("monitors").get(0).get("state").asText()).isEqualTo("DOWN");

            store.save(new CheckResult(m, "us-east", true, 200, 5, "", Instant.now().minusSeconds(1)));
            writer.apply(new IncidentEvent(IncidentEvent.Type.RESOLVED, incident, m, t, Instant.now()));
            c.awaitStatus(n -> n.get("overall").asText().equals("UP"), Duration.ofSeconds(2), json);
        } finally {
            c.close();
        }
    }

    @Test
    void eventsForOtherPagesAreNotDelivered() throws Exception {
        UUID mine = monitor("Mine"), other = monitor("Other");
        String slug = page(mine);
        page(other);
        Client c = connect(slug);
        try {
            c.awaitStatus(n -> true, Duration.ofSeconds(10), json);
            Instant t = Instant.now();
            writer.apply(new IncidentEvent(IncidentEvent.Type.OPEN, UUID.randomUUID(), other, t, t));
            assertThat(c.sawLine(l -> l.startsWith("data:"), Duration.ofSeconds(2))).isFalse();
        } finally {
            c.close();
        }
    }

    @Test
    void heartbeatKeepsConnectionsAlive() throws Exception {
        String slug = page(monitor("API"));
        Client c = connect(slug);
        try {
            c.awaitStatus(n -> true, Duration.ofSeconds(10), json);
            streams.heartbeat();
            assertThat(c.sawLine(l -> l.startsWith(":"), Duration.ofSeconds(2))).isTrue();
        } finally {
            c.close();
        }
    }

    @Test
    void subscriberCapReturns503AndDisconnectedClientsAreForgotten() throws Exception {
        String slug = page(monitor("API"));
        Client a = connect(slug), b = connect(slug);
        a.awaitStatus(n -> true, Duration.ofSeconds(10), json);
        b.awaitStatus(n -> true, Duration.ofSeconds(10), json);
        assertThat(streams.subscriberCount(slug)).isEqualTo(2);

        Client third = connect(slug);
        Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> third.statusCode == 503);

        a.close();
        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            streams.heartbeat();   // writes are how a dead connection is noticed
            assertThat(streams.subscriberCount(slug)).isEqualTo(1);
        });
        b.close();
    }
}
