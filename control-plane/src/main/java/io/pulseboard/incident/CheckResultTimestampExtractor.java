package io.pulseboard.incident;

import io.pulseboard.scheduler.CheckResult;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.streams.processor.TimestampExtractor;

/** Event time = when the check ran, not when Kafka received it. */
public class CheckResultTimestampExtractor implements TimestampExtractor {
    @Override
    public long extract(ConsumerRecord<Object, Object> record, long partitionTime) {
        return record.value() instanceof CheckResult r && r.checkedAt() != null
                ? r.checkedAt().toEpochMilli()
                : record.timestamp();
    }
}
