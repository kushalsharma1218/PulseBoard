package io.pulseboard.monitor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record MonitorResponse(UUID id, String name, String url, String method, int expectedStatus,
                              int intervalSeconds, List<String> regions, boolean enabled, Instant createdAt) {}
