package io.pulseboard.alert;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.pulseboard.AbstractIT;
import io.pulseboard.incident.IncidentEvent;
import io.pulseboard.incident.IncidentWriter;
import io.pulseboard.monitor.Monitor;
import io.pulseboard.monitor.MonitorRepository;
import io.pulseboard.monitor.MonitorRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * With the default settings a user webhook can never point the control-plane at an internal address: not when
 * it is saved, and not later if DNS for the host starts returning a private IP.
 */
class OwnerWebhookPolicyIT extends AbstractIT {

    static final WireMockServer INTERNAL = new WireMockServer(WireMockConfiguration.options().dynamicPort());

    static { INTERNAL.start(); }

    @Autowired IncidentWriter writer;
    @Autowired OutboxRelay relay;
    @Autowired MonitorRepository monitors;
    @Autowired JdbcTemplate jdbc;

    private int putUrl(String owner, String url) throws Exception {
        return mvc.perform(put("/api/alert-webhook").with(user(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("url", url))))
                .andReturn().getResponse().getStatus();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://hooks.example.com/alerts",          // https only
            "https://localhost/alerts",
            "https://127.0.0.1/alerts",
            "https://169.254.169.254/latest/meta-data",
            "https://10.0.0.5/alerts",
            "https://[::1]/alerts",
            "https://user:pass@hooks.example.com/alerts",
            "https://metadata.google.internal/",
            "ftp://hooks.example.com/",
            "not a url"})
    void rejectsUnsafeUrls(String url) throws Exception {
        assertThat(putUrl("user-" + UUID.randomUUID(), url)).isEqualTo(400);
    }

    @Test
    void acceptsAPublicHttpsUrl() throws Exception {
        assertThat(putUrl("user-" + UUID.randomUUID(), "https://hooks.example.com/pulseboard")).isEqualTo(201);
    }

    @Test
    void privateAddressIsBlockedAtSendTimeToo() {
        // Simulates a host that passed the save-time check and later resolves to an internal address.
        String owner = "user-" + UUID.randomUUID();
        jdbc.update("INSERT INTO owner_webhooks (owner_id, url, secret) VALUES (?, ?, 'whsec_x')",
                owner, "http://localhost:" + INTERNAL.port() + "/internal");
        INTERNAL.stubFor(any(anyUrl()).willReturn(ok()));
        Monitor m = new Monitor(UUID.randomUUID(), owner);
        m.apply(new MonitorRequest("API", "https://api.example.com/", null, null, 30, List.of("us-east"), true));
        UUID monitor = monitors.save(m).getId();
        UUID incident = UUID.randomUUID();
        Instant t = Instant.parse("2026-12-03T12:00:00Z");
        writer.apply(new IncidentEvent(IncidentEvent.Type.OPEN, incident, monitor, t, t));

        assertThat(relay.runOnce()).isZero();

        INTERNAL.verify(0, anyRequestedFor(anyUrl()));
        var row = jdbc.queryForMap("SELECT * FROM alert_outbox WHERE incident_id = ?", incident);
        assertThat(row.get("last_error").toString()).contains("blocked address");
    }
}
