package io.pulseboard.results;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.pulseboard.scheduler.CheckResult;
import io.pulseboard.scheduler.ResultSink;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Publishes fenced check results to Kafka. Key = monitorId, so all results of a monitor land on one
 * partition in order. The send is awaited: a failed publish surfaces as an exception to the scheduler
 * instead of being dropped silently.
 */
@Component
public class ResultPublisher implements ResultSink {

    public static final String TOPIC = "check-results";
    private static final long SEND_TIMEOUT_SECONDS = 10;

    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper mapper;

    public ResultPublisher(KafkaTemplate<String, String> kafka, ObjectMapper mapper) {
        this.kafka = kafka;
        this.mapper = mapper;
    }

    @Override
    public void accept(CheckResult result) {
        try {
            String json = mapper.writeValueAsString(result);
            kafka.send(TOPIC, result.monitorId().toString(), json).get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialize check result", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("failed to publish check result for " + result.monitorId(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while publishing check result", e);
        }
    }
}
