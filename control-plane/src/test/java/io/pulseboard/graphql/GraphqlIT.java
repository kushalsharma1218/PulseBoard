package io.pulseboard.graphql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.pulseboard.AbstractIT;
import io.pulseboard.history.ResultStore;
import io.pulseboard.monitor.Monitor;
import io.pulseboard.monitor.MonitorRepository;
import io.pulseboard.monitor.MonitorRequest;
import io.pulseboard.scheduler.CheckResult;
import io.pulseboard.search.MonitorIndexer;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.graphql.ExecutionGraphQlService;
import org.springframework.graphql.test.tester.ExecutionGraphQlServiceTester;
import org.springframework.graphql.test.tester.GraphQlTester;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class GraphqlIT extends AbstractIT {

    @Autowired ExecutionGraphQlService graphQlService;
    @Autowired MonitorRepository monitors;
    @Autowired ResultStore store;
    @Autowired MonitorIndexer indexer;
    @Autowired JdbcTemplate jdbc;

    @AfterEach
    void clearSecurity() { SecurityContextHolder.clearContext(); }

    /** Executes against the real schema/controllers as the given user (same thread => security context applies). */
    private GraphQlTester as(String sub) {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").subject(sub).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
        return ExecutionGraphQlServiceTester.create(graphQlService);
    }

    private UUID saveMonitor(String owner, String name, String url) {
        Monitor m = new Monitor(UUID.randomUUID(), owner);
        m.apply(new MonitorRequest(name, url, null, null, 30, List.of("us-east"), true));
        return monitors.save(m).getId();
    }

    private String restCreate(String owner, String name, String url) throws Exception {
        String res = mvc.perform(post("/api/monitors").with(user(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", name, "url", url, "regions", List.of("us-east")))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(res, "$.id");
    }

    @SuppressWarnings("unchecked")
    private List<String> searchNames(String owner, String q) {
        return as(owner).document("query($q: String!) { searchMonitors(query: $q) { name } }")
                .variable("q", q).execute().path("searchMonitors[*].name").entityList(String.class).get();
    }

    // ---------- queries ----------

    @Test
    @SuppressWarnings("unchecked")
    void monitorsAreOwnerScopedAndCarryLatestResultAndIncidents() {
        String owner = "gql-" + UUID.randomUUID();
        UUID withData = saveMonitor(owner, "With data", "https://a.example.com");
        saveMonitor(owner, "Without data", "https://b.example.com");
        saveMonitor("someone-else", "Not mine", "https://c.example.com");
        store.save(new CheckResult(withData, "us-east", false, 503, 77, "unexpected status 503",
                Instant.now().minusSeconds(30)));
        jdbc.update("INSERT INTO incidents (id, monitor_id, status, opened_at) VALUES (?,?,'OPEN',?)",
                UUID.randomUUID(), withData, Timestamp.from(Instant.now()));

        List<Map<String, Object>> list = as(owner).document("""
                { monitors { name url regions enabled intervalSeconds
                    latestResult { up statusCode region error }
                    incidents { status } } }""")
                .execute().path("monitors").entityList(Map.class).get().stream().map(m -> (Map<String, Object>) m).toList();

        assertThat(list).extracting(m -> m.get("name")).containsExactlyInAnyOrder("With data", "Without data");
        Map<String, Object> a = list.stream().filter(m -> m.get("name").equals("With data")).findFirst().orElseThrow();
        assertThat((Map<String, Object>) a.get("latestResult")).containsEntry("up", false)
                .containsEntry("statusCode", 503).containsEntry("region", "us-east");
        assertThat((List<Map<String, Object>>) a.get("incidents")).hasSize(1);
        Map<String, Object> b = list.stream().filter(m -> m.get("name").equals("Without data")).findFirst().orElseThrow();
        assertThat(b.get("latestResult")).isNull();
        assertThat((List<?>) b.get("incidents")).isEmpty();
    }

    @Test
    void monitorByIdOfAnotherOwnerIsNullNotAnError() {
        UUID theirs = saveMonitor("owner-x", "Theirs", "https://x.example.com");
        as("owner-y").document("query($id: ID!) { monitor(id: $id) { name } }").variable("id", theirs.toString())
                .execute().path("monitor").valueIsNull();
        as("owner-x").document("query($id: ID!) { monitor(id: $id) { name } }").variable("id", theirs.toString())
                .execute().path("monitor.name").entity(String.class).isEqualTo("Theirs");
    }

    @Test
    void paginationIsCapped() {
        String owner = "page-" + UUID.randomUUID();
        for (int i = 0; i < 5; i++) saveMonitor(owner, "M" + i, "https://m" + i + ".example.com");
        assertThat(as(owner).document("{ monitors(limit: 2) { name } }").execute()
                .path("monitors").entityList(Map.class).get()).hasSize(2);
        assertThat(as(owner).document("{ monitors(limit: 1000000) { name } }").execute()
                .path("monitors").entityList(Map.class).get()).hasSize(5);   // clamped, not an error
    }

    @Test
    void graphqlEndpointRequiresAuthentication() throws Exception {
        mvc.perform(post("/graphql").contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"{ monitors { name } }\"}"))
                .andExpect(status().isUnauthorized());
    }

    // ---------- search ----------

    @Test
    void createdMonitorBecomesSearchableIncludingTyposAndPrefixes() throws Exception {
        String owner = "s-" + UUID.randomUUID();
        restCreate(owner, "Payments API", "https://pay.example.com/health");
        restCreate(owner, "Marketing site", "https://www.example.com");

        assertThat(searchNames(owner, "payments")).containsExactly("Payments API");
        assertThat(searchNames(owner, "paymnts")).as("typo").containsExactly("Payments API");
        assertThat(searchNames(owner, "Paym")).as("prefix").containsExactly("Payments API");
        assertThat(searchNames(owner, "nothing-like-this")).isEmpty();
    }

    @Test
    void searchNeverCrossesOwners() throws Exception {
        String a = "own-a-" + UUID.randomUUID(), b = "own-b-" + UUID.randomUUID();
        restCreate(a, "Zebra service", "https://zebra.example.com");
        assertThat(searchNames(a, "zebra")).containsExactly("Zebra service");
        assertThat(searchNames(b, "zebra")).isEmpty();
    }

    @Test
    void updateAndDeleteKeepTheIndexInSync() throws Exception {
        String owner = "u-" + UUID.randomUUID();
        String id = restCreate(owner, "Old name quokka", "https://q.example.com");
        assertThat(searchNames(owner, "quokka")).hasSize(1);

        mvc.perform(put("/api/monitors/" + id).with(user(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Renamed wombat", "url", "https://q.example.com",
                                "regions", List.of("us-east")))))
                .andExpect(status().isOk());
        assertThat(searchNames(owner, "quokka")).isEmpty();
        assertThat(searchNames(owner, "wombat")).containsExactly("Renamed wombat");

        mvc.perform(delete("/api/monitors/" + id).with(user(owner))).andExpect(status().isNoContent());
        assertThat(searchNames(owner, "wombat")).isEmpty();
    }

    @Test
    void staleIndexEntriesForDeletedRowsAreDroppedBecausePostgresIsTheSourceOfTruth() {
        String owner = "stale-" + UUID.randomUUID();
        UUID id = saveMonitor(owner, "Ghost narwhal", "https://g.example.com");
        indexer.index(monitors.findById(id).orElseThrow());
        assertThat(searchNames(owner, "narwhal")).hasSize(1);

        monitors.deleteById(id);   // bypasses the sync listener: the index still has the document
        assertThat(searchNames(owner, "narwhal")).isEmpty();
    }

    @Test
    void reindexAllRepairsMonitorsThatNeverReachedTheIndex() {
        String owner = "r-" + UUID.randomUUID();
        saveMonitor(owner, "Orphan platypus", "https://p.example.com");   // written straight to the DB
        assertThat(searchNames(owner, "platypus")).isEmpty();

        indexer.reindexAll();

        assertThat(searchNames(owner, "platypus")).containsExactly("Orphan platypus");
    }

    @Test
    void searchInputIsTreatedAsTextNotQuerySyntax() {
        String owner = "inj-" + UUID.randomUUID();
        saveMonitor(owner, "Plain monitor", "https://plain.example.com");
        // would be a syntax error or a match-all if it were parsed as a query_string
        assertThat(searchNames(owner, "name:* OR (\"")).isEmpty();
        assertThat(searchNames(owner, "*")).isEmpty();
    }

    @Test
    void blankOrOversizedQueriesAreRejected() {
        as("v").document("{ searchMonitors(query: \"   \") { name } }").execute().errors().expect(e -> true);
        as("v").document("query($q: String!) { searchMonitors(query: $q) { name } }")
                .variable("q", "x".repeat(500)).execute().errors().expect(e -> true);
    }
}
