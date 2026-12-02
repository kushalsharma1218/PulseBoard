package io.pulseboard.status;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import io.pulseboard.AbstractIT;
import io.pulseboard.monitor.Monitor;
import io.pulseboard.monitor.MonitorRepository;
import io.pulseboard.monitor.MonitorRequest;
import io.pulseboard.history.ResultStore;
import io.pulseboard.scheduler.CheckResult;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "pulseboard.status.cache-seconds=0")
class StatusPagesIT extends AbstractIT {

    @Autowired MonitorRepository monitors;
    @Autowired ResultStore store;
    @Autowired JdbcTemplate jdbc;

    private UUID monitor(String owner, String name) {
        Monitor m = new Monitor(UUID.randomUUID(), owner);
        m.apply(new MonitorRequest(name, "https://secret-origin.example.com/health", null, null, 30,
                List.of("us-east"), true));
        return monitors.save(m).getId();
    }

    private String slug() { return "page-" + UUID.randomUUID().toString().substring(0, 8); }

    private void createPage(String owner, String slug, UUID... monitorIds) throws Exception {
        mvc.perform(post("/api/status-pages").with(user(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("slug", slug, "title", "Acme Status",
                                "monitorIds", List.of(monitorIds)))))
                .andExpect(status().isCreated());
    }

    private void result(UUID monitor, boolean up, Instant at) {
        store.save(new CheckResult(monitor, "us-east", up, up ? 200 : 500, 5, up ? "" : "boom", at));
    }

    private String state(String slug) throws Exception {
        String body = mvc.perform(get("/status/" + slug)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(body, "$.monitors[0].state");
    }

    @Test
    void publicPageShowsNamesAndStatesButLeaksNothingPrivate() throws Exception {
        UUID m = monitor("alice", "API");
        String slug = slug();
        createPage("alice", slug, m);

        String body = mvc.perform(get("/status/" + slug))   // no credentials
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title", is("Acme Status")))
                .andExpect(jsonPath("$.monitors", hasSize(1)))
                .andExpect(jsonPath("$.monitors[0].name", is("API")))
                .andExpect(jsonPath("$.monitors[0].state", is("UNKNOWN")))
                .andExpect(jsonPath("$.overall", is("UNKNOWN")))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("secret-origin").doesNotContain("alice").doesNotContain(m.toString());
    }

    @Test
    void ownersCannotCreateUnlimitedPages() throws Exception {
        String owner = "page-hoarder-" + UUID.randomUUID();
        UUID m = monitor(owner, "API");
        for (int i = 0; i < 20; i++) createPage(owner, slug(), m);   // default limit: 20
        mvc.perform(post("/api/status-pages").with(user(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("slug", slug(), "title", "one too many",
                                "monitorIds", List.of(m)))))
                .andExpect(status().isConflict());
    }

    @Test
    void stateFollowsChecksAndIncidents() throws Exception {
        UUID m = monitor("alice", "API");
        String slug = slug();
        createPage("alice", slug, m);
        Instant now = Instant.now();

        result(m, true, now.minusSeconds(10));
        assertThat(state(slug)).isEqualTo("UP");

        result(m, false, now.minusSeconds(5));
        assertThat(state(slug)).isEqualTo("DEGRADED");   // failing, but no incident yet

        UUID incident = UUID.randomUUID();
        jdbc.update("INSERT INTO incidents (id, monitor_id, status, opened_at) VALUES (?,?,'OPEN',?)",
                incident, m, Timestamp.from(now));
        assertThat(state(slug)).isEqualTo("DOWN");
        mvc.perform(get("/status/" + slug)).andExpect(jsonPath("$.overall", is("DOWN")));

        jdbc.update("UPDATE incidents SET status='RESOLVED', resolved_at=now() WHERE id=?", incident);
        result(m, true, now.minusSeconds(1));
        assertThat(state(slug)).isEqualTo("UP");
    }

    @Test
    void staleResultsAndDisabledMonitorsAreUnknown() throws Exception {
        UUID stale = monitor("alice", "Stale");
        result(stale, true, Instant.now().minusSeconds(3600));
        String slug = slug();
        createPage("alice", slug, stale);
        assertThat(state(slug)).isEqualTo("UNKNOWN");

        UUID disabled = monitor("alice", "Off");
        result(disabled, true, Instant.now().minusSeconds(5));
        jdbc.update("UPDATE monitors SET enabled = false WHERE id = ?", disabled);
        String slug2 = slug();
        createPage("alice", slug2, disabled);
        assertThat(state(slug2)).isEqualTo("UNKNOWN");
    }

    @Test
    void unknownOrMalformedSlugIs404() throws Exception {
        mvc.perform(get("/status/does-not-exist")).andExpect(status().isNotFound());
        mvc.perform(get("/status/A")).andExpect(status().isNotFound());
        mvc.perform(get("/status/does-not-exist/stream")).andExpect(status().isNotFound());
    }

    @Test
    void cannotPublishSomeoneElsesMonitor() throws Exception {
        UUID alices = monitor("alice", "Private");
        mvc.perform(post("/api/status-pages").with(user("bob")).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("slug", slug(), "title", "x",
                                "monitorIds", List.of(alices)))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void validationAndConflicts() throws Exception {
        UUID m = monitor("alice", "API");
        String slug = slug();
        createPage("alice", slug, m);
        String dup = json.writeValueAsString(Map.of("slug", slug, "title", "t", "monitorIds", List.of(m)));
        mvc.perform(post("/api/status-pages").with(user("alice")).contentType(MediaType.APPLICATION_JSON).content(dup))
                .andExpect(status().isConflict());
        for (var bad : List.of(
                Map.of("slug", "Bad Slug!", "title", "t", "monitorIds", List.of(m)),
                Map.of("slug", slug(), "title", "", "monitorIds", List.of(m)),
                Map.of("slug", slug(), "title", "t", "monitorIds", List.of()))) {
            mvc.perform(post("/api/status-pages").with(user("alice")).contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(bad)))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/status-pages").contentType(MediaType.APPLICATION_JSON).content(dup))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void ownersListAndDeleteOnlyTheirOwnPages() throws Exception {
        UUID m = monitor("carol", "API");
        String slug = slug();
        createPage("carol", slug, m);

        mvc.perform(get("/api/status-pages").with(user("carol"))).andExpect(jsonPath("$[0].slug", is(slug)));
        mvc.perform(get("/api/status-pages").with(user("dave"))).andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(delete("/api/status-pages/" + slug).with(user("dave"))).andExpect(status().isNotFound());
        mvc.perform(delete("/api/status-pages/" + slug).with(user("carol"))).andExpect(status().isNoContent());
        mvc.perform(get("/status/" + slug)).andExpect(status().isNotFound());
    }
}
