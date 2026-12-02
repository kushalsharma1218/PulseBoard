package io.pulseboard.history;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.pulseboard.results.ResultPublisher;
import io.pulseboard.scheduler.CheckResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Writes check results to Cassandra. Malformed records are logged and skipped (a poison message must
 * not stall the partition); Cassandra failures propagate so the container's error handler retries.
 */
@Component
public class ResultConsumer {

    private static final Logger log = LoggerFactory.getLogger(ResultConsumer.class);

    private final ResultStore store;
    private final ObjectMapper mapper;

    public ResultConsumer(ResultStore store, ObjectMapper mapper) {
        this.store = store;
        this.mapper = mapper;
    }

    @KafkaListener(topics = ResultPublisher.TOPIC, groupId = "history-writer")
    void onMessage(String json) {
        CheckResult result;
        try {
            result = mapper.readValue(json, CheckResult.class);
        } catch (JsonProcessingException e) {
            log.error("skipping malformed check result: {}", json, e);
            return;
        }
        store.save(result);
    }
}
