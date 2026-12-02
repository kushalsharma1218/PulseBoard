package io.pulseboard.scheduler;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param endpoints      region name -> "host:port" of that region's probe agent
 * @param allowPlaintext dev/test only: talk to agents without TLS. Default false (TLS required).
 * @param tls            optional PEM files: caFile = trust anchor for agents (default: system trust store);
 *                       certFile + keyFile = client identity for mTLS
 */
@ConfigurationProperties("pulseboard.probes")
public record ProbeProperties(Map<String, String> endpoints, boolean allowPlaintext, Tls tls) {

    public record Tls(String caFile, String certFile, String keyFile) {}

    public ProbeProperties {
        endpoints = endpoints == null ? Map.of() : Map.copyOf(endpoints);
        tls = tls == null ? new Tls(null, null, null) : tls;
    }
}
