package io.pulseboard.incident;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param failureThreshold   failed checks (any region) within the window that open an incident
 * @param windowSeconds      sliding window length
 * @param staleRegionSeconds a region whose last result is older than this is ignored when deciding to resolve
 */
@ConfigurationProperties("pulseboard.incidents")
public record IncidentProperties(int failureThreshold, int windowSeconds, int staleRegionSeconds) {
    public IncidentProperties {
        if (failureThreshold <= 0) failureThreshold = 3;
        if (windowSeconds <= 0) windowSeconds = 120;
        if (staleRegionSeconds <= 0) staleRegionSeconds = 300;
    }
}
