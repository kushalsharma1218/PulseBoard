package io.pulseboard.monitor;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MonitorControllerIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired TestRestTemplate rest;

    private Map<String, Object> body(String url) {
        return Map.of("name", "Home", "url", url, "regions", java.util.List.of("us-east", "eu-west"));
    }

    @Test
    void createReturns201WithIdAndDefaults() {
        ResponseEntity<Map> r = rest.postForEntity("/api/monitors", body("https://example.com"), Map.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(r.getBody().get("id")).isNotNull();
        assertThat(r.getBody().get("intervalSeconds")).isEqualTo(30);
        assertThat(r.getBody().get("method")).isEqualTo("GET");
        assertThat(r.getBody().get("expectedStatus")).isEqualTo(200);
    }

    @Test
    void invalidUrlReturns400() {
        ResponseEntity<Map> r = rest.postForEntity("/api/monitors", body("not-a-url"), Map.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void getMissingReturns404() {
        ResponseEntity<Map> r = rest.getForEntity("/api/monitors/" + UUID.randomUUID(), Map.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void updateThenDelete() {
        Map created = rest.postForEntity("/api/monitors", body("https://example.com"), Map.class).getBody();
        String id = (String) created.get("id");

        rest.put("/api/monitors/" + id, body("https://example.org"));
        Map fetched = rest.getForEntity("/api/monitors/" + id, Map.class).getBody();
        assertThat(fetched.get("url")).isEqualTo("https://example.org");

        rest.delete("/api/monitors/" + id);
        assertThat(rest.getForEntity("/api/monitors/" + id, Map.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }
}
