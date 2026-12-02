package io.pulseboard.results;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.pulseboard.AbstractIT;
import io.pulseboard.scheduler.CheckResult;
import io.pulseboard.scheduler.ResultSink;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

class ResultPublisherIT extends AbstractIT {

    @Autowired ResultSink sink;
    @Autowired ObjectMapper mapper;
    @Value("${spring.kafka.bootstrap-servers}") String bootstrap;

    private List<ConsumerRecord<String, String>> consumeFor(UUID monitorId, int expected) {
        try (var c = new KafkaConsumer<String, String>(Map.<String, Object>of(
                "bootstrap.servers", bootstrap, "group.id", "it-" + UUID.randomUUID(),
                "auto.offset.reset", "earliest",
                "key.deserializer", StringDeserializer.class.getName(),
                "value.deserializer", StringDeserializer.class.getName()))) {
            c.subscribe(List.of(ResultPublisher.TOPIC));
            List<ConsumerRecord<String, String>> mine = new ArrayList<>();
            long deadline = System.currentTimeMillis() + 30_000;
            while (mine.size() < expected && System.currentTimeMillis() < deadline) {
                for (var r : c.poll(Duration.ofMillis(500))) {
                    if (r.key().equals(monitorId.toString())) mine.add(r);
                }
            }
            return mine;
        }
    }

    private CheckResult result(UUID id, String region, boolean up, long latency) {
        return new CheckResult(id, region, up, up ? 200 : 500, latency, up ? "" : "unexpected status 500",
                Instant.parse("2026-12-02T12:00:00Z"));
    }

    @Test
    void publishedResultIsConsumableWithKeyAndJson() throws Exception {
        UUID id = UUID.randomUUID();
        sink.accept(result(id, "eu-west", false, 42));

        var records = consumeFor(id, 1);
        assertThat(records).hasSize(1);
        assertThat(records.get(0).key()).isEqualTo(id.toString());
        CheckResult back = mapper.readValue(records.get(0).value(), CheckResult.class);
        assertThat(back).isEqualTo(result(id, "eu-west", false, 42));
        assertThat(records.get(0).value()).contains("\"checkedAt\":\"2026-12-02T12:00:00Z\"");
    }

    @Test
    void sameMonitorResultsKeepOrderOnOnePartition() {
        UUID id = UUID.randomUUID();
        for (int i = 1; i <= 5; i++) sink.accept(result(id, "us-east", true, i));

        var records = consumeFor(id, 5);
        assertThat(records).hasSize(5);
        assertThat(records.stream().map(ConsumerRecord::partition).distinct()).hasSize(1);
        assertThat(records).extracting(r -> mapper.readValue(r.value(), CheckResult.class).latencyMs())
                .containsExactly(1L, 2L, 3L, 4L, 5L);
    }
}
