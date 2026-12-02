package io.pulseboard.search;

import java.util.UUID;

/** Published inside the transaction that created, changed or deleted a monitor. */
public record MonitorChanged(UUID monitorId) {}
