package io.pulseboard.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import io.grpc.Grpc;
import io.grpc.InsecureServerCredentials;
import io.grpc.Server;
import io.grpc.ServerCredentials;
import io.grpc.TlsServerCredentials;
import io.grpc.stub.StreamObserver;
import io.pulseboard.monitor.Monitor;
import io.pulseboard.monitor.MonitorRequest;
import io.pulseboard.probe.v1.CheckRequest;
import io.pulseboard.probe.v1.CheckResponse;
import io.pulseboard.probe.v1.ProbeGrpc;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Plain JUnit (no Spring): the probe channel is encrypted by default and mTLS is enforced when configured. */
class ProbeClientTlsTest {

    static TestCerts certs;
    static Server mtlsServer;
    static Server plainServer;

    static ProbeGrpc.ProbeImplBase fake() {
        return new ProbeGrpc.ProbeImplBase() {
            @Override
            public void check(CheckRequest req, StreamObserver<CheckResponse> out) {
                out.onNext(CheckResponse.newBuilder().setUp(true).setStatusCode(200).setRegion("r").build());
                out.onCompleted();
            }
        };
    }

    @BeforeAll
    static void start() throws Exception {
        certs = TestCerts.generate();
        ServerCredentials mtls = TlsServerCredentials.newBuilder()
                .keyManager(certs.cert.toFile(), certs.key.toFile())
                .trustManager(certs.cert.toFile())
                .clientAuth(TlsServerCredentials.ClientAuth.REQUIRE).build();
        mtlsServer = Grpc.newServerBuilderForPort(0, mtls).addService(fake()).build().start();
        plainServer = Grpc.newServerBuilderForPort(0, InsecureServerCredentials.create())
                .addService(fake()).build().start();
    }

    @AfterAll
    static void stop() {
        mtlsServer.shutdownNow();
        plainServer.shutdownNow();
    }

    private static Monitor monitor() {
        Monitor m = new Monitor(UUID.randomUUID(), "o");
        m.apply(new MonitorRequest("m", "https://example.com", null, null, 30, List.of("r"), true));
        return m;
    }

    private static ProbeClient client(Server s, boolean plaintext, String ca, String cert, String key) {
        return new ProbeClient(new ProbeProperties(Map.of("r", "localhost:" + s.getPort()), plaintext,
                new ProbeProperties.Tls(ca, cert, key)), new io.pulseboard.monitor.HeaderVault(""));
    }

    @Test
    void mtlsWithClientCertSucceeds() {
        var c = client(mtlsServer, false, certs.cert.toString(), certs.cert.toString(), certs.key.toString());
        assertThat(c.check(monitor(), "r").up()).isTrue();
        c.close();
    }

    @Test
    void mtlsServerRejectsClientWithoutCertificate() {
        var c = client(mtlsServer, false, certs.cert.toString(), "", "");
        var r = c.check(monitor(), "r");
        assertThat(r.up()).isFalse();
        assertThat(r.error()).contains("unreachable");
        c.close();
    }

    @Test
    void defaultClientRefusesPlaintextServer() {
        var c = client(plainServer, false, "", "", "");
        var r = c.check(monitor(), "r");
        assertThat(r.up()).isFalse();
        assertThat(r.error()).contains("unreachable");
        c.close();
    }

    @Test
    void explicitPlaintextFlagStillWorksForDev() {
        var c = client(plainServer, true, "", "", "");
        assertThat(c.check(monitor(), "r").up()).isTrue();
        c.close();
    }
}
