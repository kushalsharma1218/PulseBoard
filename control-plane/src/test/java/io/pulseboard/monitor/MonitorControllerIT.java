package io.pulseboard.monitor;

import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.jayway.jsonpath.JsonPath;
import io.pulseboard.AbstractIT;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class MonitorControllerIT extends AbstractIT {

    private String body(String url) throws Exception {
        return json.writeValueAsString(Map.of("name", "Home", "url", url, "regions", List.of("us-east", "eu-west")));
    }

    private String create(String url) throws Exception {
        String res = mvc.perform(post("/api/monitors").with(user("alice")).contentType(MediaType.APPLICATION_JSON)
                        .content(body(url)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(res, "$.id");
    }

    @Test
    void createReturns201WithIdAndDefaults() throws Exception {
        mvc.perform(post("/api/monitors").with(user("alice")).contentType(MediaType.APPLICATION_JSON)
                        .content(body("https://example.com")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").exists())
                .andExpect(jsonPath("$.intervalSeconds", is(30)))
                .andExpect(jsonPath("$.method", is("GET")))
                .andExpect(jsonPath("$.expectedStatus", is(200)));
    }

    @Test
    void invalidUrlReturns400() throws Exception {
        mvc.perform(post("/api/monitors").with(user("alice")).contentType(MediaType.APPLICATION_JSON)
                        .content(body("not-a-url")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void getMissingReturns404() throws Exception {
        mvc.perform(get("/api/monitors/" + UUID.randomUUID()).with(user("alice")))
                .andExpect(status().isNotFound());
    }

    @Test
    void updateThenDelete() throws Exception {
        String id = create("https://example.com");
        mvc.perform(put("/api/monitors/" + id).with(user("alice")).contentType(MediaType.APPLICATION_JSON)
                        .content(body("https://example.org")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/monitors/" + id).with(user("alice")))
                .andExpect(jsonPath("$.url", is("https://example.org")));
        mvc.perform(delete("/api/monitors/" + id).with(user("alice"))).andExpect(status().isNoContent());
        mvc.perform(get("/api/monitors/" + id).with(user("alice"))).andExpect(status().isNotFound());
    }
}
