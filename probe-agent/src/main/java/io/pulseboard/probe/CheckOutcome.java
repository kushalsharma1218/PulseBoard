package io.pulseboard.probe;

public record CheckOutcome(boolean up, int statusCode, long latencyMs, String error) {

    static CheckOutcome down(int statusCode, long latencyMs, String error) {
        return new CheckOutcome(false, statusCode, latencyMs, error);
    }
}
