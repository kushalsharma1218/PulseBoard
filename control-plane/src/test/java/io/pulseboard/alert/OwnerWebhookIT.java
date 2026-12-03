package io.pulseboard.alert;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.jayway.jsonpath.JsonPath;
import io.pulseboard.AbstractIT;
import io.pulseboard.incident.IncidentEvent;
import io.pulseboard.incident.IncidentWriter;
import io.pulseboard.monitor.Monitor;
import io.pulseboard.monitor.MonitorRepository;
import io.pulseboard.monitor.MonitorRequest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Users register their own webhook and get alerts for their own monitors there. */
class OwnerWebhookIT extends AbstractIT {

    static final WireMockServer HOOK = new WireMockServer(WireMockConfiguration.options().dynamicPort());

    static { HOOK.start(); }

    @DynamicPropertySource
    static void alerts(DynamicPropertyRegistry r) {
        r.add("pulseboard.alerts.webhook-url", () -> "");          // no operator webhook
        r.add("pulseboard.alerts.allow-private-webhooks", () -> "true");   // WireMock runs on localhost
        r.add("pulseboard.alerts.retry-attempts", () -> "1");
        r.add("pulseboard.alerts.circuit-minimum-calls", () -> "2");
        r.add("pulseboard.alerts.circuit-open-seconds", () -> "60");
        r.add("pulseboard.alerts.delivery-timeout-seconds", () -> "1");
    }

    @Autowired IncidentWriter writer;
    @Autowired OutboxRelay relay;
    @Autowired MonitorRepository monitors;
    @Autowired JdbcTemplate jdbc;

    private final Instant t0 = Instant.parse("2026-12-03T12:00:00Z");

    @BeforeEach
    void reset() {
        jdbc.update("DELETE FROM alert_outbox");
        HOOK.resetAll();
        HOOK.stubFor(any(anyUrl()).willReturn(ok()));
    }

    private static String owner() { return "user-" + UUID.randomUUID(); }

    private String hook(String path) { return "http://localhost:" + HOOK.port() + path; }

    private String register(String owner, String url) throws Exception {
        String body = mvc.perform(put("/api/alert-webhook").with(user(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("url", url))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.secret");
    }

    private UUID monitor(String owner) {
        Monitor m = new Monitor(UUID.randomUUID(), owner);
        m.apply(new MonitorRequest("Checkout API", "https://api.example.com/health", null, null, 30,
                List.of("us-east"), true));
        return monitors.save(m).getId();
    }

    private UUID openIncident(UUID monitor) {
        UUID incident = UUID.randomUUID();
        writer.apply(new IncidentEvent(IncidentEvent.Type.OPEN, incident, monitor, t0, t0));
        return incident;
    }

    private Map<String, Object> row(UUID incident) {
        return jdbc.queryForMap("SELECT * FROM alert_outbox WHERE incident_id = ?", incident);
    }

    private static String sign(String secret, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes()));
    }

    // ---- settings API ----

    @Test
    void secretIsShownOnCreateAndRotateOnly() throws Exception {
        String owner = owner();
        String secret = register(owner, hook("/a"));
        assertThat(secret).startsWith("whsec_").hasSize(6 + 64);

        mvc.perform(get("/api/alert-webhook").with(user(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.url").value(hook("/a")))
                .andExpect(jsonPath("$.secret").doesNotExist());

        // changing the URL keeps the secret and does not reveal it
        mvc.perform(put("/api/alert-webhook").with(user(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("url", hook("/b")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.url").value(hook("/b")))
                .andExpect(jsonPath("$.secret").doesNotExist());
        assertThat(jdbc.queryForObject("SELECT secret FROM owner_webhooks WHERE owner_id = ?", String.class, owner))
                .isEqualTo(secret);

        mvc.perform(post("/api/alert-webhook/rotate-secret").with(user(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.secret", Matchers.startsWith("whsec_")))
                .andExpect(jsonPath("$.secret", Matchers.not(secret)));

        mvc.perform(delete("/api/alert-webhook").with(user(owner))).andExpect(status().isNoContent());
        mvc.perform(get("/api/alert-webhook").with(user(owner))).andExpect(status().isNotFound());
        mvc.perform(delete("/api/alert-webhook").with(user(owner))).andExpect(status().isNotFound());
    }

    @Test
    void usersOnlySeeTheirOwnWebhook() throws Exception {
        register(owner(), hook("/mine"));
        mvc.perform(get("/api/alert-webhook").with(user(owner()))).andExpect(status().isNotFound());
    }

    @Test
    void requiresLogin() throws Exception {
        mvc.perform(get("/api/alert-webhook")).andExpect(status().isUnauthorized());
    }

    // ---- delivery ----

    @Test
    void alertGoesToTheMonitorOwnersWebhookSignedWithTheirSecret() throws Exception {
        String owner = owner();
        String secret = register(owner, hook("/owner"));
        UUID incident = openIncident(monitor(owner));

        assertThat(row(incident)).containsEntry("destination", "OWNER").containsEntry("owner_id", owner);
        assertThat(relay.runOnce()).isEqualTo(1);

        var req = HOOK.findAll(postRequestedFor(urlEqualTo("/owner"))).get(0);
        assertThat(req.getBodyAsString()).contains("\"type\":\"incident.opened\"").contains(incident.toString());
        assertThat(req.getHeader("X-Pulseboard-Signature")).isEqualTo(sign(secret, req.getBodyAsString()));
        assertThat(req.getHeader("Idempotency-Key")).isEqualTo(row(incident).get("id").toString());
        assertThat(row(incident)).containsEntry("status", "SENT");
    }

    @Test
    void otherUsersMonitorsNeverReachYourWebhook() throws Exception {
        register(owner(), hook("/someone-else"));
        UUID incident = openIncident(monitor(owner()));   // owner without a webhook

        assertThat(jdbc.queryForObject("SELECT count(*) FROM alert_outbox WHERE incident_id = ?", Integer.class, incident))
                .isZero();
        relay.runOnce();
        HOOK.verify(0, postRequestedFor(urlEqualTo("/someone-else")));
    }

    @Test
    void removingTheWebhookCancelsAlertsNotYetSent() throws Exception {
        String owner = owner();
        register(owner, hook("/gone"));
        UUID incident = openIncident(monitor(owner));
        mvc.perform(delete("/api/alert-webhook").with(user(owner))).andExpect(status().isNoContent());

        assertThat(relay.runOnce()).isZero();
        assertThat(row(incident)).containsEntry("status", "CANCELLED");
        HOOK.verify(0, postRequestedFor(urlEqualTo("/gone")));
    }

    @Test
    void oneUsersBrokenEndpointDoesNotHoldUpAnotherUsersAlerts() throws Exception {
        String broken = owner(), healthy = owner();
        HOOK.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post("/broken").willReturn(serverError()));
        register(broken, hook("/broken"));
        register(healthy, hook("/healthy"));
        UUID b = monitor(broken), h = monitor(healthy);

        for (int i = 0; i < 3; i++) openIncident(b);       // trips only the broken user's breaker
        relay.runOnce();
        jdbc.update("UPDATE alert_outbox SET next_attempt_at = now() WHERE status = 'PENDING'");

        UUID ok = openIncident(h);
        assertThat(relay.runOnce()).isEqualTo(1);
        assertThat(row(ok)).containsEntry("status", "SENT");
        HOOK.verify(1, postRequestedFor(urlEqualTo("/healthy")));
    }

    @Test
    void aReceiverThatNeverFinishesAnsweringIsCutOffWithoutDelayingOthers() throws Exception {
        String slow = owner(), fast = owner();
        // 4 s is under the 10 s socket timeout, so only the hard per-delivery deadline (1 s here) stops it.
        HOOK.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post("/slow").willReturn(ok().withFixedDelay(4000)));
        register(slow, hook("/slow"));
        register(fast, hook("/fast"));
        UUID stuck = openIncident(monitor(slow));
        UUID ok = openIncident(monitor(fast));

        long start = System.nanoTime();
        assertThat(relay.runOnce()).isEqualTo(1);
        long tookMs = (System.nanoTime() - start) / 1_000_000;

        assertThat(tookMs).as("relay run time").isLessThan(3000);
        assertThat(row(ok)).containsEntry("status", "SENT");
        assertThat(row(stuck)).containsEntry("status", "PENDING").containsEntry("attempts", 1);
        assertThat(row(stuck).get("last_error").toString()).contains("did not answer within");
    }
}
