package io.pulseboard.scheduler;

import java.time.Instant;
import java.util.UUID;

public record CheckResult(UUID monitorId, String region, boolean up, int statusCode, long latencyMs,
                          String error, Instant checkedAt) {}
