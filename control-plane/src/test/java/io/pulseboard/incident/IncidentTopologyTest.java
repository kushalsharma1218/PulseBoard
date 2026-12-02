package io.pulseboard.incident;

import static org.assertj.core.api.Assertions.assertThat;

import io.pulseboard.scheduler.CheckResult;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;
import org.apache.kafka.streams.errors.LogAndContinueExceptionHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class IncidentTopologyTest {

    static final Instant T0 = Instant.parse("2026-12-02T12:00:00Z");

    TopologyTestDriver driver;
    TestInputTopic<String, CheckResult> in;
    TestInputTopic<String, String> rawIn;
    TestOutputTopic<String, IncidentEvent> out;
    UUID m1 = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        var builder = new StreamsBuilder();
        IncidentTopology.build(builder, new IncidentProperties(3, 120, 300));
        Properties p = new Properties();
        p.put(StreamsConfig.APPLICATION_ID_CONFIG, "incident-test-" + UUID.randomUUID());
        p.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:1234");
        p.put(StreamsConfig.STATESTORE_CACHE_MAX_BYTES_CONFIG, 0);
        p.put(StreamsConfig.STATE_DIR_CONFIG, java.nio.file.Files.createTempDirectory("ks-test").toString());
        p.put(StreamsConfig.DEFAULT_DESERIALIZATION_EXCEPTION_HANDLER_CLASS_CONFIG, LogAndContinueExceptionHandler.class);
        driver = new TopologyTestDriver(builder.build(), p);
        in = driver.createInputTopic(IncidentTopology.INPUT, new StringSerializer(),
                JsonSerde.of(CheckResult.class).serializer());
        rawIn = driver.createInputTopic(IncidentTopology.INPUT, new StringSerializer(), new StringSerializer());
        out = driver.createOutputTopic(IncidentTopology.OUTPUT, Serdes.String().deserializer(),
                JsonSerde.of(IncidentEvent.class).deserializer());
    }

    @AfterEach
    void tearDown() {
        try { driver.close(); } catch (Exception ignored) { /* RocksDB temp dir cleanup on Windows */ }
    }

    private void send(UUID monitor, String region, boolean up, long offsetSeconds) {
        Instant t = T0.plusSeconds(offsetSeconds);
        in.pipeInput(monitor.toString(),
                new CheckResult(monitor, region, up, up ? 200 : 500, 10, up ? "" : "unexpected status 500", t), t);
    }

    @Test
    void singleFailureOpensNothing() {
        send(m1, "us-east", false, 0);
        assertThat(out.readKeyValuesToList()).isEmpty();
    }

    @Test
    void threeFailuresWithinWindowAcrossRegionsOpenExactlyOneIncident() {
        send(m1, "us-east", false, 0);
        send(m1, "eu-west", false, 30);
        send(m1, "us-east", false, 60);

        List<IncidentEvent> events = out.readValuesToList();
        assertThat(events).hasSize(1);
        IncidentEvent e = events.get(0);
        assertThat(e.type()).isEqualTo(IncidentEvent.Type.OPEN);
        assertThat(e.monitorId()).isEqualTo(m1);
        assertThat(e.incidentId()).isNotNull();
        assertThat(e.at()).isEqualTo(T0.plusSeconds(60));
    }

    @Test
    void failuresSpreadBeyondWindowDoNotOpen() {
        send(m1, "us-east", false, 0);
        send(m1, "us-east", false, 100);
        send(m1, "us-east", false, 200);
        send(m1, "us-east", false, 300);
        assertThat(out.readValuesToList()).isEmpty();
    }

    @Test
    void moreFailuresWhileOpenDoNotOpenAgain() {
        for (int i = 0; i < 8; i++) send(m1, "us-east", false, i * 15L);
        assertThat(out.readValuesToList()).extracting(IncidentEvent::type).containsExactly(IncidentEvent.Type.OPEN);
    }

    @Test
    void recoveryResolvesSameIncidentOnlyWhenAllRegionsAreUp() {
        send(m1, "us-east", false, 0);
        send(m1, "eu-west", false, 20);
        send(m1, "us-east", false, 40);
        var opened = out.readValuesToList();
        assertThat(opened).hasSize(1);

        send(m1, "us-east", true, 60);   // eu-west still failing -> not resolved
        assertThat(out.readValuesToList()).isEmpty();

        send(m1, "eu-west", true, 80);   // everyone up -> resolved
        var resolved = out.readValuesToList();
        assertThat(resolved).hasSize(1);
        assertThat(resolved.get(0).type()).isEqualTo(IncidentEvent.Type.RESOLVED);
        assertThat(resolved.get(0).incidentId()).isEqualTo(opened.get(0).incidentId());
        assertThat(resolved.get(0).openedAt()).isEqualTo(opened.get(0).at());
        assertThat(resolved.get(0).at()).isEqualTo(T0.plusSeconds(80));
    }

    @Test
    void upWithoutOpenIncidentEmitsNothing() {
        send(m1, "us-east", true, 0);
        send(m1, "us-east", true, 30);
        assertThat(out.readValuesToList()).isEmpty();
    }

    @Test
    void monitorsAreIndependent() {
        UUID m2 = UUID.randomUUID();
        send(m1, "us-east", false, 0);
        send(m2, "us-east", false, 10);
        send(m1, "us-east", false, 20);
        send(m2, "us-east", false, 30);
        send(m1, "us-east", false, 40);   // only m1 reaches 3
        var events = out.readValuesToList();
        assertThat(events).hasSize(1);
        assertThat(events.get(0).monitorId()).isEqualTo(m1);
    }

    @Test
    void newOutageAfterResolveGetsNewIncidentId() {
        for (int i = 0; i < 3; i++) send(m1, "us-east", false, i * 20L);
        send(m1, "us-east", true, 100);
        for (int i = 0; i < 3; i++) send(m1, "us-east", false, 1000 + i * 20L);

        var events = out.readValuesToList();
        assertThat(events).extracting(IncidentEvent::type)
                .containsExactly(IncidentEvent.Type.OPEN, IncidentEvent.Type.RESOLVED, IncidentEvent.Type.OPEN);
        assertThat(events.get(2).incidentId()).isNotEqualTo(events.get(0).incidentId());
    }

    @Test
    void staleRegionDoesNotBlockResolution() {
        send(m1, "dead-region", false, 0);          // reports once, then the region disappears
        send(m1, "us-east", false, 10);
        send(m1, "us-east", false, 20);
        assertThat(out.readValuesToList()).hasSize(1);

        send(m1, "us-east", true, 1000);             // dead-region last seen > 300s ago
        var events = out.readValuesToList();
        assertThat(events).extracting(IncidentEvent::type).containsExactly(IncidentEvent.Type.RESOLVED);
    }

    @Test
    void malformedRecordIsSkippedAndProcessingContinues() {
        rawIn.pipeInput(m1.toString(), "this is not json", T0);
        for (int i = 0; i < 3; i++) send(m1, "us-east", false, 10 + i * 10L);
        assertThat(out.readValuesToList()).extracting(IncidentEvent::type).containsExactly(IncidentEvent.Type.OPEN);
    }
}
