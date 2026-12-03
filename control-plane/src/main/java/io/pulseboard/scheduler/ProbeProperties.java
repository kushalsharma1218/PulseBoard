package io.pulseboard.scheduler;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param endpoints      region name -> "host:port" of that region's probe agent; a blank address leaves the
 *                       region out entirely
 * @param allowPlaintext dev/test only: talk to agents without TLS. Default false (TLS required).
 * @param tls            optional PEM files: caFile = trust anchor for agents (default: system trust store);
 *                       certFile + keyFile = client identity for mTLS
 */
@ConfigurationProperties("pulseboard.probes")
public record ProbeProperties(Map<String, String> endpoints, boolean allowPlaintext, Tls tls) {

    public record Tls(String caFile, String certFile, String keyFile) {}

    public ProbeProperties {
        endpoints = endpoints == null ? Map.of() : endpoints.entrySet().stream()
                .filter(e -> e.getValue() != null && !e.getValue().isBlank())
                .collect(java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
        tls = tls == null ? new Tls(null, null, null) : tls;
    }
}
