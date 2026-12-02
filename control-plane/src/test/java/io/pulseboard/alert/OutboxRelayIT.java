package io.pulseboard.alert;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.pulseboard.AbstractIT;
import io.pulseboard.incident.IncidentEvent;
import io.pulseboard.incident.IncidentWriter;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

class OutboxRelayIT extends AbstractIT {

    static final WireMockServer HOOK = new WireMockServer(WireMockConfiguration.options().dynamicPort());
    static final String SECRET = "test-secret";

    static { HOOK.start(); }

    @DynamicPropertySource
    static void alerts(DynamicPropertyRegistry r) {
        r.add("pulseboard.alerts.webhook-url", () -> "http://localhost:" + HOOK.port() + "/hook");
        r.add("pulseboard.alerts.webhook-secret", () -> SECRET);
        r.add("pulseboard.alerts.retry-attempts", () -> "2");
        r.add("pulseboard.alerts.retry-wait-millis", () -> "10");
        r.add("pulseboard.alerts.circuit-minimum-calls", () -> "3");
        r.add("pulseboard.alerts.circuit-open-seconds", () -> "1");
        r.add("pulseboard.alerts.max-attempts", () -> "3");
    }

    @Autowired IncidentWriter writer;
    @Autowired OutboxRelay relay;
    @Autowired WebhookNotifier notifier;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void reset() {
        jdbc.update("DELETE FROM alert_outbox");
        HOOK.resetAll();
        notifier.circuitBreaker().reset();
    }

    private final Instant t0 = Instant.parse("2026-12-02T12:00:00Z");

    private UUID open() {
        UUID incident = UUID.randomUUID();
        writer.apply(new IncidentEvent(IncidentEvent.Type.OPEN, incident, UUID.randomUUID(), t0, t0));
        return incident;
    }

    private Map<String, Object> row(UUID incident, String type) {
        return jdbc.queryForMap("SELECT * FROM alert_outbox WHERE incident_id = ? AND type = ?", incident, type);
    }

    private int outboxCount() {
        return jdbc.queryForObject("SELECT count(*) FROM alert_outbox", Integer.class);
    }

    private void dueNow() { jdbc.update("UPDATE alert_outbox SET next_attempt_at = now() WHERE status = 'PENDING'"); }

    // ---- enqueue (transactional outbox) ----

    @Test
    void stateChangesEnqueueExactlyOneAlertEach() {
        UUID incident = UUID.randomUUID(), monitor = UUID.randomUUID();
        var open = new IncidentEvent(IncidentEvent.Type.OPEN, incident, monitor, t0, t0);
        var resolved = new IncidentEvent(IncidentEvent.Type.RESOLVED, incident, monitor, t0, t0.plusSeconds(300));

        writer.apply(open);
        writer.apply(open);       // redelivery
        assertThat(outboxCount()).isEqualTo(1);
        writer.apply(resolved);
        writer.apply(resolved);   // redelivery
        writer.apply(open);       // late redelivery of OPEN after RESOLVED
        assertThat(outboxCount()).isEqualTo(2);
        assertThat(row(incident, "incident.opened").get("status")).isEqualTo("PENDING");
        assertThat((String) row(incident, "incident.resolved").get("payload")).contains(incident.toString());
    }

    // ---- delivery ----

    @Test
    void deliversSignedWebhookWithIdempotencyKeyAndMarksSent() throws Exception {
        HOOK.stubFor(post("/hook").willReturn(ok()));
        UUID incident = open();
        String id = row(incident, "incident.opened").get("id").toString();

        assertThat(relay.runOnce()).isEqualTo(1);

        var req = HOOK.getAllServeEvents().get(0).getRequest();
        assertThat(req.getHeader("Idempotency-Key")).isEqualTo(id);
        String body = req.getBodyAsString();
        assertThat(body).contains("\"type\":\"incident.opened\"").contains(incident.toString());
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(), "HmacSHA256"));
        assertThat(req.getHeader("X-Pulseboard-Signature"))
                .isEqualTo("sha256=" + java.util.HexFormat.of().formatHex(mac.doFinal(body.getBytes())));
        assertThat(row(incident, "incident.opened")).containsEntry("status", "SENT");
        assertThat(row(incident, "incident.opened").get("sent_at")).isNotNull();

        assertThat(relay.runOnce()).as("sent rows are never re-sent").isZero();
        HOOK.verify(1, postRequestedFor(urlEqualTo("/hook")));
    }

    @Test
    void transientWebhookFailureIsRetriedAndDeliveredOnce() {
        String s = "flaky";
        HOOK.stubFor(post("/hook").inScenario(s).whenScenarioStateIs(Scenario.STARTED)
                .willReturn(serverError()).willSetStateTo("one"));
        HOOK.stubFor(post("/hook").inScenario(s).whenScenarioStateIs("one")
                .willReturn(ok()));   // 2nd call (the in-process retry) succeeds
        UUID incident = open();

        assertThat(relay.runOnce()).isEqualTo(1);

        HOOK.verify(2, postRequestedFor(urlEqualTo("/hook")));
        assertThat(row(incident, "incident.opened")).containsEntry("status", "SENT");
    }

    @Test
    void persistentFailureBacksOffThenDeadLettersAfterMaxAttempts() {
        HOOK.stubFor(post("/hook").willReturn(serverError()));
        UUID incident = open();

        relay.runOnce();
        var r1 = row(incident, "incident.opened");
        assertThat(r1).containsEntry("status", "PENDING").containsEntry("attempts", 1);
        assertThat(r1.get("last_error").toString()).contains("500");
        assertThat(relay.runOnce()).as("not due yet: backoff").isZero();

        jdbc.update("UPDATE alert_outbox SET next_attempt_at = now() WHERE incident_id = ?", incident);
        notifier.circuitBreaker().reset();
        relay.runOnce();
        assertThat(row(incident, "incident.opened")).containsEntry("attempts", 2).containsEntry("status", "PENDING");

        jdbc.update("UPDATE alert_outbox SET next_attempt_at = now() WHERE incident_id = ?", incident);
        notifier.circuitBreaker().reset();
        relay.runOnce();
        assertThat(row(incident, "incident.opened")).containsEntry("attempts", 3).containsEntry("status", "FAILED");
    }

    @Test
    void circuitOpensStopsCallingTheWebhookAndDoesNotBurnAttempts() throws Exception {
        HOOK.stubFor(post("/hook").willReturn(serverError()));
        UUID a = open(), b = open(), c = open();

        relay.runOnce();                                   // enough failures to trip the breaker
        assertThat(notifier.circuitBreaker().getState()).isEqualTo(CircuitBreaker.State.OPEN);
        int callsWhenOpened = HOOK.getAllServeEvents().size();

        dueNow();
        relay.runOnce();                                   // breaker open: nothing may hit the network
        assertThat(HOOK.getAllServeEvents()).hasSize(callsWhenOpened);

        // rows that were only deferred keep attempts == 0 (an outage must not dead-letter alerts)
        long untouched = List.of(a, b, c).stream()
                .filter(i -> ((Number) row(i, "incident.opened").get("attempts")).intValue() == 0).count();
        assertThat(untouched).isGreaterThanOrEqualTo(1);

        // recovery: webhook healthy again, breaker half-opens after the wait and closes on success
        HOOK.resetAll();
        HOOK.stubFor(post("/hook").willReturn(ok()));
        Thread.sleep(1200);
        dueNow();
        int delivered = relay.runOnce();
        assertThat(delivered).isPositive();
        assertThat(notifier.circuitBreaker().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void concurrentRelaysNeverDeliverTheSameAlertTwice() {
        HOOK.stubFor(post("/hook").willReturn(ok().withFixedDelay(150)));
        for (int i = 0; i < 6; i++) open();

        var f1 = CompletableFuture.supplyAsync(relay::runOnce);
        var f2 = CompletableFuture.supplyAsync(relay::runOnce);
        int total = f1.join() + f2.join();

        assertThat(total).isEqualTo(6);
        HOOK.verify(6, postRequestedFor(urlEqualTo("/hook")));
    }

    @Test
    void crashedClaimIsRedeliveredAfterTheLeaseExpires() {
        HOOK.stubFor(post("/hook").willReturn(ok()));
        UUID incident = open();
        // simulate a relay that claimed the row (lease pushed into the future) and then died
        jdbc.update("UPDATE alert_outbox SET next_attempt_at = now() + interval '60 seconds' WHERE incident_id = ?", incident);
        assertThat(relay.runOnce()).isZero();
        jdbc.update("UPDATE alert_outbox SET next_attempt_at = now() - interval '1 second' WHERE incident_id = ?", incident);
        assertThat(relay.runOnce()).isEqualTo(1);
        assertThat(row(incident, "incident.opened")).containsEntry("status", "SENT");
    }
}
