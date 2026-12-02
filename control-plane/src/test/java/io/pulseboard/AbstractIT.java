package io.pulseboard;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.containers.PostgreSQLContainer;

import com.fasterxml.jackson.databind.ObjectMapper;

/** Shared singleton Postgres container for all integration tests. */
@SpringBootTest
@AutoConfigureMockMvc
public abstract class AbstractIT {

    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");

    static final org.testcontainers.containers.GenericContainer<?> REDIS =
            new org.testcontainers.containers.GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static final org.testcontainers.containers.KafkaContainer KAFKA = new org.testcontainers.containers.KafkaContainer(
            org.testcontainers.utility.DockerImageName.parse("confluentinc/cp-kafka:7.6.1"));

    static final org.testcontainers.containers.CassandraContainer<?> CASSANDRA =
            new org.testcontainers.containers.CassandraContainer<>("cassandra:4.1")
                    .withEnv("MAX_HEAP_SIZE", "512M").withEnv("HEAP_NEWSIZE", "128M")
                    .withStartupTimeout(java.time.Duration.ofMinutes(4));

    static final org.testcontainers.containers.GenericContainer<?> ES =
            new org.testcontainers.containers.GenericContainer<>("docker.elastic.co/elasticsearch/elasticsearch:8.13.4")
                    .withEnv("discovery.type", "single-node")
                    .withEnv("xpack.security.enabled", "false")
                    .withEnv("ES_JAVA_OPTS", "-Xms512m -Xmx512m")
                    .withExposedPorts(9200)
                    .waitingFor(org.testcontainers.containers.wait.strategy.Wait
                            .forHttp("/_cluster/health?wait_for_status=yellow&timeout=60s").forPort(9200)
                            .forStatusCode(200).withStartupTimeout(java.time.Duration.ofMinutes(4)));

    static {
        PG.start();
        REDIS.start();
        KAFKA.start();
        CASSANDRA.start();
        ES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", PG::getJdbcUrl);
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
        r.add("spring.cassandra.contact-points",
                () -> CASSANDRA.getContactPoint().getHostString() + ":" + CASSANDRA.getContactPoint().getPort());
        r.add("spring.cassandra.local-datacenter", CASSANDRA::getLocalDatacenter);
        r.add("spring.elasticsearch.uris", () -> "http://" + ES.getHost() + ":" + ES.getMappedPort(9200));
        r.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        r.add("spring.data.redis.host", REDIS::getHost);
        r.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper json;

    protected static RequestPostProcessor user(String sub) {
        return jwt().jwt(j -> j.subject(sub));
    }
}
