package io.pulseboard.security;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.jayway.jsonpath.JsonPath;
import io.pulseboard.AbstractIT;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class SecurityIT extends AbstractIT {

    @Test
    void noTokenIs401() throws Exception {
        mvc.perform(get("/api/monitors")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/monitors").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void otherUsersMonitorIs404AndNotListed() throws Exception {
        String payload = json.writeValueAsString(
                Map.of("name", "Secret", "url", "https://secret.example.com", "regions", List.of("us-east")));
        String res = mvc.perform(post("/api/monitors").with(user("owner-a")).contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(res, "$.id");

        mvc.perform(get("/api/monitors/" + id).with(user("owner-b"))).andExpect(status().isNotFound());
        mvc.perform(put("/api/monitors/" + id).with(user("owner-b")).contentType(MediaType.APPLICATION_JSON)
                .content(payload)).andExpect(status().isNotFound());
        mvc.perform(delete("/api/monitors/" + id).with(user("owner-b"))).andExpect(status().isNotFound());
        mvc.perform(get("/api/monitors").with(user("owner-b"))).andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(get("/api/monitors/" + id).with(user("owner-a"))).andExpect(status().isOk());
    }

    @Test
    void actuatorIsNotPublicOnTheApiPort() throws Exception {
        // health/metrics are served on the separate management port (see MetricsEndpointIT)
        mvc.perform(get("/actuator/health")).andExpect(status().isUnauthorized());
    }
}
