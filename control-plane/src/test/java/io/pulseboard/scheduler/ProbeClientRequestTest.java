package io.pulseboard.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import io.grpc.Grpc;
import io.grpc.InsecureServerCredentials;
import io.grpc.Server;
import io.grpc.stub.StreamObserver;
import io.pulseboard.monitor.HeaderVault;
import io.pulseboard.monitor.Monitor;
import io.pulseboard.monitor.MonitorRequest;
import io.pulseboard.net.HeaderRules.Header;
import io.pulseboard.probe.v1.CheckRequest;
import io.pulseboard.probe.v1.CheckResponse;
import io.pulseboard.probe.v1.ProbeGrpc;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What the control plane sends to an agent for a monitor's headers, body check and slow limit. */
class ProbeClientRequestTest {

    static final HeaderVault VAULT = new HeaderVault(Base64.getEncoder().encodeToString(new byte[32]));
    static final AtomicReference<CheckRequest> received = new AtomicReference<>();
    static Server server;
    static ProbeClient client;

    @BeforeAll
    static void start() throws Exception {
        server = Grpc.newServerBuilderForPort(0, InsecureServerCredentials.create())
                .addService(new ProbeGrpc.ProbeImplBase() {
                    @Override
                    public void check(CheckRequest req, StreamObserver<CheckResponse> out) {
                        received.set(req);
                        out.onNext(CheckResponse.newBuilder().setUp(true).setStatusCode(200).setRegion("r").build());
                        out.onCompleted();
                    }
                }).build().start();
        client = new ProbeClient(new ProbeProperties(Map.of("r", "localhost:" + server.getPort()), true,
                new ProbeProperties.Tls(null, null, null)), VAULT);
    }

    @AfterAll
    static void stop() {
        client.close();
        server.shutdownNow();
    }

    @BeforeEach
    void reset() { received.set(null); }

    private static Monitor monitor(String bodyContains, Integer slowAfterMs) {
        Monitor m = new Monitor(UUID.randomUUID(), "o");
        m.apply(new MonitorRequest("m", "https://example.com", null, null, 30, List.of("r"), true,
                null, bodyContains, slowAfterMs));
        return m;
    }

    @Test
    void sendsDecryptedHeadersBodyCheckAndSlowLimit() {
        Monitor m = monitor("\"ok\"", 1500);
        var headers = List.of(new Header("Authorization", "Bearer t"), new Header("X-Env", "prod"));
        m.setRequestHeaders(VAULT.seal(m.getId(), headers), List.of("Authorization", "X-Env"));

        assertThat(client.check(m, "r").up()).isTrue();

        CheckRequest req = received.get();
        assertThat(req.getHeadersList()).extracting(h -> h.getName() + "=" + h.getValue())
                .containsExactly("Authorization=Bearer t", "X-Env=prod");
        assertThat(req.getBodyContains()).isEqualTo("\"ok\"");
        assertThat(req.getSlowAfterMs()).isEqualTo(1500);
    }

    @Test
    void plainMonitorSendsNoExtras() {
        client.check(monitor(null, null), "r");
        CheckRequest req = received.get();
        assertThat(req.getHeadersCount()).isZero();
        assertThat(req.getBodyContains()).isEmpty();
        assertThat(req.getSlowAfterMs()).isZero();
    }

    @Test
    void unreadableHeadersMeanNoCheckIsSent() {
        Monitor m = monitor(null, null);
        // sealed for a different monitor, so it cannot be opened for this one
        m.setRequestHeaders(VAULT.seal(UUID.randomUUID(), List.of(new Header("X-Api-Key", "k"))), List.of("X-Api-Key"));

        var result = client.check(m, "r");

        assertThat(result.up()).isFalse();
        assertThat(result.error()).contains("save them again");
        assertThat(received.get()).isNull();
    }
}
