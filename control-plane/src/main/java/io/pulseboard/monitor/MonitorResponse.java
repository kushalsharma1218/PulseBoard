package io.pulseboard.monitor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Header values are never returned, only their names. */
public record MonitorResponse(UUID id, String name, String url, String method, int expectedStatus,
                              int intervalSeconds, List<String> regions, boolean enabled, Instant createdAt,
                              List<String> headerNames, String bodyContains, Integer slowAfterMs) {}
