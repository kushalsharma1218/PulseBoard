package io.pulseboard.probe;

import io.grpc.InsecureServerCredentials;
import io.grpc.ServerCredentials;
import io.grpc.TlsServerCredentials;
import io.pulseboard.net.AddressPolicy;
import java.io.File;
import java.io.IOException;
import java.security.GeneralSecurityException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class ProbeAgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(ProbeAgentApplication.class, args);
    }

    @Bean
    HttpChecker httpChecker(@Value("${probe.allow-private-addresses:false}") boolean allowPrivate) {
        return new HttpChecker(allowPrivate ? a -> true : AddressPolicy::isPublic);
    }

    @Bean
    AgentMetrics agentMetrics(@Value("${probe.region}") String region) { return new AgentMetrics(region); }

    /** Prometheus scrape + k8s health on a side port. Negative port disables it. */
    @Bean(destroyMethod = "stop")
    MetricsServer metricsServer(@Value("${probe.metrics-port:9091}") int port, AgentMetrics metrics)
            throws IOException {
        return MetricsServer.enabled(port) ? new MetricsServer(port, metrics) : null;
    }

    @Bean
    ProbeService probeService(@Value("${probe.region}") String region, HttpChecker checker, AgentMetrics metrics) {
        return new ProbeService(region, checker, metrics);
    }

    /**
     * TLS when cert+key are configured (mTLS too when a client CA is given). Plaintext only with the
     * explicit allow-plaintext flag; otherwise startup fails rather than silently serving unencrypted.
     */
    @Bean
    ServerCredentials serverCredentials(
            @Value("${probe.allow-plaintext:false}") boolean allowPlaintext,
            @Value("${probe.tls.cert-file:}") String certFile,
            @Value("${probe.tls.key-file:}") String keyFile,
            @Value("${probe.tls.client-ca-file:}") String clientCaFile) throws IOException, GeneralSecurityException {
        if (!certFile.isBlank() && !keyFile.isBlank()) {
            var b = TlsServerCredentials.newBuilder().keyManager(new File(certFile), new File(keyFile));
            if (!clientCaFile.isBlank()) {
                b.trustManager(new File(clientCaFile)).clientAuth(TlsServerCredentials.ClientAuth.REQUIRE);
            }
            return b.build();
        }
        if (allowPlaintext) return InsecureServerCredentials.create();
        throw new IllegalStateException(
                "probe.tls.cert-file/key-file are required (or set probe.allow-plaintext=true for local dev)");
    }

    @Bean
    GrpcServerLifecycle grpcServer(@Value("${probe.grpc-port}") int port, ProbeService service,
                                   ServerCredentials credentials) {
        return new GrpcServerLifecycle(port, service, credentials);
    }
}
