package io.pulseboard.alert;

import java.util.UUID;

public record OutboxMessage(UUID id, String type, String payload, int attempts) {}
