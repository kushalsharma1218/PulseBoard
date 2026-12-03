package io.pulseboard.scheduler;

import io.grpc.ChannelCredentials;
import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.ManagedChannel;
import io.grpc.TlsChannelCredentials;
import java.io.File;
import java.io.IOException;
import io.pulseboard.monitor.HeaderVault;
import io.pulseboard.monitor.Monitor;
import io.pulseboard.probe.v1.Header;
import io.pulseboard.probe.v1.CheckRequest;
import io.pulseboard.probe.v1.CheckResponse;
import io.pulseboard.probe.v1.ProbeGrpc;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

@Component
public class ProbeClient {

    static final int CHECK_TIMEOUT_MS = 10_000;

    private final Map<String, String> endpoints;
    private final ChannelCredentials credentials;
    private final Map<String, ManagedChannel> channels = new ConcurrentHashMap<>();
    private final HeaderVault vault;

    public ProbeClient(ProbeProperties props, HeaderVault vault) {
        this.endpoints = props.endpoints();
        this.credentials = credentials(props);
        this.vault = vault;
    }

    /** TLS unless plaintext was explicitly allowed; mTLS when a client cert/key is configured. */
    static ChannelCredentials credentials(ProbeProperties props) {
        if (props.allowPlaintext()) return InsecureChannelCredentials.create();
        var tls = props.tls();
        TlsChannelCredentials.Builder b = TlsChannelCredentials.newBuilder();
        try {
            if (has(tls.caFile())) b.trustManager(new File(tls.caFile()));
            if (has(tls.certFile()) && has(tls.keyFile())) {
                b.keyManager(new File(tls.certFile()), new File(tls.keyFile()));
            }
            return b.build();
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load probe TLS material", e);
        }
    }

    /** Never throws: transport failures become a down result. */
    public CheckResult check(Monitor m, String region) {
        String endpoint = endpoints.get(region);
        if (endpoint == null) return down(m, region, "no probe agent configured for region " + region);
        CheckRequest.Builder req = CheckRequest.newBuilder().setUrl(m.getUrl()).setMethod(m.getMethod())
                .setExpectedStatus(m.getExpectedStatus()).setTimeoutMs(CHECK_TIMEOUT_MS);
        if (m.getBodyContains() != null) req.setBodyContains(m.getBodyContains());
        if (m.getSlowAfterMs() != null) req.setSlowAfterMs(m.getSlowAfterMs());
        try {
            // Without its headers the check would test something else (usually a 401), so it is not sent at all.
            vault.open(m.getId(), m.getRequestHeaders())
                    .forEach(h -> req.addHeaders(Header.newBuilder().setName(h.name()).setValue(h.value())));
        } catch (HeaderVault.UnreadableException e) {
            return down(m, region, e.getMessage());
        }
        try {
            CheckResponse r = ProbeGrpc.newBlockingStub(channels.computeIfAbsent(endpoint, this::open))
                    .withDeadlineAfter(CHECK_TIMEOUT_MS + 3_000L, TimeUnit.MILLISECONDS)
                    .check(req.build());
            return new CheckResult(m.getId(), region, r.getUp(), r.getStatusCode(), r.getLatencyMs(),
                    r.getError(), Instant.now());
        } catch (RuntimeException e) {
            return down(m, region, "probe agent unreachable: " + e.getMessage());
        }
    }

    private static boolean has(String path) { return path != null && !path.isBlank(); }

    private ManagedChannel open(String endpoint) {
        return Grpc.newChannelBuilder(endpoint, credentials).build();
    }

    private static CheckResult down(Monitor m, String region, String error) {
        return new CheckResult(m.getId(), region, false, 0, 0, error, Instant.now());
    }

    @PreDestroy
    void close() { channels.values().forEach(ManagedChannel::shutdownNow); }
}
