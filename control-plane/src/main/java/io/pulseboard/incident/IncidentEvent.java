package io.pulseboard.incident;

import java.time.Instant;
import java.util.UUID;

/** @param openedAt when the incident opened (same as {@code at} for OPEN); @param at when this event happened */
public record IncidentEvent(Type type, UUID incidentId, UUID monitorId, Instant openedAt, Instant at) {
    public enum Type { OPEN, RESOLVED }
}
