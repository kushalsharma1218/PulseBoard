package io.pulseboard.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import io.pulseboard.AbstractIT;
import io.pulseboard.monitor.Monitor;
import io.pulseboard.monitor.MonitorRepository;
import io.pulseboard.monitor.MonitorRequest;
import io.pulseboard.probe.v1.CheckRequest;
import io.pulseboard.probe.v1.CheckResponse;
import io.pulseboard.probe.v1.ProbeGrpc;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@Import(CheckSchedulerIT.Sinks.class)
class CheckSchedulerIT extends AbstractIT {

    static final AtomicInteger PROBE_CALLS = new AtomicInteger();
    static final Server FAKE_PROBE;

    static {
        try {
            FAKE_PROBE = NettyServerBuilder.forPort(0).addService(new ProbeGrpc.ProbeImplBase() {
                @Override
                public void check(CheckRequest req, StreamObserver<CheckResponse> out) {
                    PROBE_CALLS.incrementAndGet();
                    out.onNext(CheckResponse.newBuilder().setUp(true).setStatusCode(200).setLatencyMs(5)
                            .setRegion("fake").build());
                    out.onCompleted();
                }
            }).build().start();
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void probes(DynamicPropertyRegistry r) {
        r.add("pulseboard.probes.allow-plaintext", () -> "true"); // fake agent is plaintext; TLS covered in ProbeClientTlsTest
        r.add("pulseboard.probes.endpoints.us-east",() -> "localhost:" + FAKE_PROBE.getPort());
        r.add("pulseboard.probes.endpoints.eu-west", () -> "localhost:" + FAKE_PROBE.getPort());
    }

    @TestConfiguration
    static class Sinks {
        @Bean @Primary CollectingSink collectingSink() { return new CollectingSink(); }
    }

    static class CollectingSink implements ResultSink {
        final List<CheckResult> results = new CopyOnWriteArrayList<>();
        public void accept(CheckResult r) { results.add(r); }
    }

    @Autowired CheckScheduler scheduler;
    @Autowired MonitorRepository repo;
    @Autowired CollectingSink sink;

    @BeforeEach
    void clean() {
        repo.deleteAll();
        sink.results.clear();
        PROBE_CALLS.set(0);
    }

    private Monitor monitor(boolean enabled, String... regions) {
        Monitor m = new Monitor(UUID.randomUUID(), "owner");
        m.apply(new MonitorRequest("m", "https://example.com", null, null, 30, List.of(regions), enabled));
        return repo.save(m);
    }

    @Test
    void oneCheckPerMonitorPerRegionPerTick() {
        monitor(true, "us-east", "eu-west");
        Instant now = Instant.parse("2026-12-02T12:00:05Z");
        assertThat(scheduler.runOnce(now)).isEqualTo(2);
        assertThat(PROBE_CALLS.get()).isEqualTo(2);
        assertThat(sink.results).extracting(CheckResult::region).containsExactlyInAnyOrder("us-east", "eu-west");
        assertThat(sink.results).allMatch(CheckResult::up);
    }

    @Test
    void secondSchedulerInSameTickDoesNothing() throws Exception {
        monitor(true, "us-east");
        Instant now = Instant.parse("2026-12-02T12:01:10Z");
        // two "instances" racing in the same tick
        var t1 = java.util.concurrent.CompletableFuture.supplyAsync(() -> scheduler.runOnce(now));
        var t2 = java.util.concurrent.CompletableFuture.supplyAsync(() -> scheduler.runOnce(now.plusSeconds(3)));
        assertThat(t1.get() + t2.get()).isEqualTo(1);
        assertThat(PROBE_CALLS.get()).isEqualTo(1);
        assertThat(sink.results).hasSize(1);
    }

    @Test
    void nextTickRunsAgain() {
        monitor(true, "us-east");
        assertThat(scheduler.runOnce(Instant.parse("2026-12-02T12:02:00Z"))).isEqualTo(1);
        assertThat(scheduler.runOnce(Instant.parse("2026-12-02T12:02:30Z"))).isEqualTo(1);
        assertThat(PROBE_CALLS.get()).isEqualTo(2);
    }

    @Test
    void disabledMonitorsAreSkipped() {
        monitor(false, "us-east");
        assertThat(scheduler.runOnce(Instant.parse("2026-12-02T12:03:00Z"))).isZero();
        assertThat(PROBE_CALLS.get()).isZero();
    }

    @Test
    void regionWithoutProbeAgentYieldsDownResultNotCrash() {
        monitor(true, "mars-1");
        assertThat(scheduler.runOnce(Instant.parse("2026-12-02T12:04:00Z"))).isEqualTo(1);
        assertThat(sink.results).singleElement().satisfies(r -> {
            assertThat(r.up()).isFalse();
            assertThat(r.error()).contains("no probe agent");
        });
    }
}
