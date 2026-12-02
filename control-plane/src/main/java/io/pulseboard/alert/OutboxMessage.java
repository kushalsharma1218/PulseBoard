package io.pulseboard.alert;

import java.util.UUID;

/** One claimed alert. {@code ownerId} is set for {@link Destination#OWNER} rows. */
public record OutboxMessage(UUID id, String type, String payload, int attempts, Destination destination, String ownerId) {

    public enum Destination { OPERATOR, OWNER }
}
