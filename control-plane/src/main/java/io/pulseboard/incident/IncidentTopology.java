package io.pulseboard.incident;

import io.pulseboard.scheduler.CheckResult;
import java.time.Duration;
import java.util.Set;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.common.utils.Bytes;
import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.Grouped;
import org.apache.kafka.streams.kstream.KStream;
import org.apache.kafka.streams.kstream.Materialized;
import org.apache.kafka.streams.kstream.Produced;
import org.apache.kafka.streams.kstream.SlidingWindows;
import org.apache.kafka.streams.processor.api.ProcessorSupplier;
import org.apache.kafka.streams.state.StoreBuilder;
import org.apache.kafka.streams.state.Stores;
import org.apache.kafka.streams.state.WindowStore;

public final class IncidentTopology {

    public static final String INPUT = "check-results";
    public static final String OUTPUT = "incident-events";
    static final Duration GRACE = Duration.ofSeconds(30);

    private IncidentTopology() {}

    /**
     * check-results --(failed only)--> sliding-window count per monitor ----\
     *        \------------------------------> raw results -------------------+--> IncidentProcessor --> incident-events
     */
    public static KStream<String, IncidentEvent> build(StreamsBuilder builder, IncidentProperties props) {
        var resultSerde = JsonSerde.of(CheckResult.class);

        KStream<String, CheckResult> results = builder.stream(INPUT,
                Consumed.with(Serdes.String(), resultSerde).withTimestampExtractor(new CheckResultTimestampExtractor()));

        KStream<String, Signal> failureCounts = results
                .filter((k, r) -> !r.up())
                .groupByKey(Grouped.with(Serdes.String(), resultSerde))
                .windowedBy(SlidingWindows.ofTimeDifferenceAndGrace(Duration.ofSeconds(props.windowSeconds()), GRACE))
                .count(Materialized.<String, Long, WindowStore<Bytes, byte[]>>as("failure-window")
                        .withKeySerde(Serdes.String()).withValueSerde(Serdes.Long()))
                .toStream()
                .map((wk, count) -> KeyValue.pair(wk.key(), Signal.failures(count, wk.window().endTime())));

        KStream<String, Signal> rawResults = results.mapValues(Signal::result);

        KStream<String, IncidentEvent> events = failureCounts.merge(rawResults)
                .process(supplier(props));
        events.to(OUTPUT, Produced.with(Serdes.String(), JsonSerde.of(IncidentEvent.class)));
        return events;
    }

    private static ProcessorSupplier<String, Signal, String, IncidentEvent> supplier(IncidentProperties props) {
        return new ProcessorSupplier<>() {
            @Override
            public org.apache.kafka.streams.processor.api.Processor<String, Signal, String, IncidentEvent> get() {
                return new IncidentProcessor(props);
            }

            @Override
            public Set<StoreBuilder<?>> stores() {
                return Set.of(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(IncidentProcessor.STORE),
                        Serdes.String(), JsonSerde.of(IncidentState.class)));
            }
        };
    }
}
