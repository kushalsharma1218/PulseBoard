package io.pulseboard.monitor;

import static org.hamcrest.Matchers.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.jayway.jsonpath.JsonPath;
import io.pulseboard.AbstractIT;
import io.pulseboard.net.HeaderRules.Header;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

class MonitorRequestOptionsIT extends AbstractIT {

    @Autowired JdbcTemplate jdbc;
    @Autowired HeaderVault vault;

    private Map<String, Object> body(Object... extra) {
        Map<String, Object> b = new HashMap<>(Map.of("name", "API", "url", "https://api.example.com/health"));
        for (int i = 0; i < extra.length; i += 2) b.put((String) extra[i], extra[i + 1]);
        return b;
    }

    private static Map<String, Object> header(String name, String value) {
        Map<String, Object> h = new HashMap<>();
        h.put("name", name);
        h.put("value", value);
        return h;
    }

    private ResultActions send(String method, String path, Map<String, Object> body) throws Exception {
        var req = method.equals("POST") ? post(path) : put(path);
        return mvc.perform(req.with(user("alice")).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)));
    }

    private String create(Map<String, Object> body) throws Exception {
        String res = send("POST", "/api/monitors", body).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(res, "$.id");
    }

    private List<Header> stored(String id) {
        String sealed = jdbc.queryForObject("SELECT request_headers FROM monitors WHERE id = ?", String.class,
                UUID.fromString(id));
        return vault.open(UUID.fromString(id), sealed);
    }

    @Test
    void headersAreStoredEncryptedAndNeverReturned() throws Exception {
        String res = send("POST", "/api/monitors", body("headers", List.of(header("Authorization", "Bearer tok-123"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.headerNames", contains("Authorization")))
                .andReturn().getResponse().getContentAsString();
        assertThat(res).doesNotContain("tok-123");
        String id = JsonPath.read(res, "$.id");
        String raw = jdbc.queryForObject("SELECT request_headers FROM monitors WHERE id = ?", String.class, UUID.fromString(id));
        assertThat(raw).startsWith("v1:").doesNotContain("tok-123");
        assertThat(stored(id)).containsExactly(new Header("Authorization", "Bearer tok-123"));
        mvc.perform(get("/api/monitors/" + id).with(user("alice")))
                .andExpect(content().string(not(containsString("tok-123"))));
    }

    @Test
    void headerWithoutValueKeepsTheSavedValue() throws Exception {
        String id = create(body("headers", List.of(header("Authorization", "Bearer old"), header("X-Env", "prod"))));
        // keep Authorization, change X-Env, add X-Team
        send("PUT", "/api/monitors/" + id, body("headers",
                List.of(header("authorization", null), header("X-Env", "staging"), header("X-Team", "core"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.headerNames", contains("authorization", "X-Env", "X-Team")));
        assertThat(stored(id)).containsExactly(new Header("authorization", "Bearer old"),
                new Header("X-Env", "staging"), new Header("X-Team", "core"));
    }

    @Test
    void leavingHeadersOutKeepsThemAndAnEmptyListRemovesThem() throws Exception {
        String id = create(body("headers", List.of(header("X-Api-Key", "k"))));
        send("PUT", "/api/monitors/" + id, body()).andExpect(jsonPath("$.headerNames", contains("X-Api-Key")));
        send("PUT", "/api/monitors/" + id, body("headers", List.of())).andExpect(jsonPath("$.headerNames", empty()));
        assertThat(stored(id)).isEmpty();
    }

    @Test
    void keepingAHeaderThatWasNeverSavedIsRefused() throws Exception {
        String id = create(body());
        send("PUT", "/api/monitors/" + id, body("headers", List.of(header("X-Api-Key", null))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.headers", is("enter a value for the X-Api-Key header")));
    }

    @Test
    void unsafeHeadersAreRefused() throws Exception {
        send("POST", "/api/monitors", body("headers", List.of(header("Host", "internal.local"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.headers", is("the Host header cannot be set")));
        send("POST", "/api/monitors", body("headers", List.of(header("X-A", "a\r\nX-Injected: 1"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.headers", containsString("line breaks")));
        send("POST", "/api/monitors", body("headers", List.of(header("X-A", "1"), header("x-a", "2"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.headers", containsString("twice")));
        send("POST", "/api/monitors", body("headers", List.of(header("bad name", "1"))))
                .andExpect(status().isBadRequest());
        var eleven = java.util.stream.IntStream.range(0, 11).mapToObj(i -> header("X-" + i, "v")).toList();
        send("POST", "/api/monitors", body("headers", eleven)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.headers").exists());
    }

    @Test
    void bodyCheckAndSlowLimitAreSavedAndCleared() throws Exception {
        String id = create(body("bodyContains", "\"status\":\"ok\"", "slowAfterMs", 2000));
        mvc.perform(get("/api/monitors/" + id).with(user("alice")))
                .andExpect(jsonPath("$.bodyContains", is("\"status\":\"ok\"")))
                .andExpect(jsonPath("$.slowAfterMs", is(2000)));
        send("PUT", "/api/monitors/" + id, body()).andExpect(jsonPath("$.slowAfterMs", is(2000)));
        send("PUT", "/api/monitors/" + id, body("bodyContains", "", "slowAfterMs", 0))
                .andExpect(jsonPath("$.bodyContains").value(nullValue()))
                .andExpect(jsonPath("$.slowAfterMs").value(nullValue()));
    }

    @Test
    void bodyCheckNeedsARequestWithABody() throws Exception {
        send("POST", "/api/monitors", body("method", "HEAD", "bodyContains", "ok"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.bodyContains", containsString("HEAD")));
    }

    @Test
    void slowLimitMustBeUnderTheCheckTimeout() throws Exception {
        send("POST", "/api/monitors", body("slowAfterMs", 20000))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.slowAfterMs").exists());
    }
}
