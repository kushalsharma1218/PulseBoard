package io.pulseboard.probe;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.grpc.Grpc;
import io.grpc.ManagedChannel;
import io.grpc.TlsChannelCredentials;
import io.pulseboard.probe.v1.CheckRequest;
import io.pulseboard.probe.v1.ProbeGrpc;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Key;
import java.security.KeyStore;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

class ProbeAgentTlsIT {

    @Test
    void refusesToStartWithoutTlsOrExplicitPlaintextFlag() {
        assertThatThrownBy(() -> SpringApplication.run(ProbeAgentApplication.class,
                "--probe.grpc-port=0", "--probe.region=x"))
                .hasRootCauseMessage("probe.tls.cert-file/key-file are required (or set probe.allow-plaintext=true for local dev)");
    }

    @Test
    void servesMtlsWhenConfiguredAndRejectsClientsWithoutCert() throws Exception {
        Path[] pem = generate();
        try (ConfigurableApplicationContext ctx = SpringApplication.run(ProbeAgentApplication.class,
                "--probe.grpc-port=0", "--probe.region=tls-region",
                "--probe.tls.cert-file=" + pem[0], "--probe.tls.key-file=" + pem[1],
                "--probe.tls.client-ca-file=" + pem[0])) {
            int port = ctx.getBean(GrpcServerLifecycle.class).port();
            var req = CheckRequest.newBuilder().setUrl("http://127.0.0.1:1/").setTimeoutMs(1000).build();

            ManagedChannel good = Grpc.newChannelBuilder("localhost:" + port, TlsChannelCredentials.newBuilder()
                    .trustManager(pem[0].toFile()).keyManager(pem[0].toFile(), pem[1].toFile()).build()).build();
            var r = ProbeGrpc.newBlockingStub(good).check(req);
            assertThat(r.getRegion()).isEqualTo("tls-region");
            assertThat(r.getError()).contains("blocked address");
            good.shutdownNow();

            ManagedChannel noCert = Grpc.newChannelBuilder("localhost:" + port,
                    TlsChannelCredentials.newBuilder().trustManager(pem[0].toFile()).build()).build();
            assertThatThrownBy(() -> ProbeGrpc.newBlockingStub(noCert).check(req))
                    .isInstanceOf(io.grpc.StatusRuntimeException.class);
            noCert.shutdownNow();
        }
    }

    /** @return [cert.pem, key.pem] for CN=localhost, generated with keytool. */
    private static Path[] generate() throws Exception {
        Path dir = Files.createTempDirectory("probe-certs");
        Path ks = dir.resolve("ks.p12"), cert = dir.resolve("cert.pem"), key = dir.resolve("key.pem");
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        run(keytool, "-genkeypair", "-alias", "t", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=localhost",
                "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-validity", "2", "-storetype", "PKCS12",
                "-keystore", ks.toString(), "-storepass", "changeit", "-keypass", "changeit");
        run(keytool, "-exportcert", "-rfc", "-alias", "t", "-keystore", ks.toString(), "-storepass", "changeit",
                "-file", cert.toString());
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(ks)) { store.load(in, "changeit".toCharArray()); }
        Key k = store.getKey("t", "changeit".toCharArray());
        Files.writeString(key, "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8)).encodeToString(k.getEncoded())
                + "\n-----END PRIVATE KEY-----\n");
        return new Path[] {cert, key};
    }

    private static void run(String... cmd) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) throw new IllegalStateException("keytool failed: " + out);
    }
}
