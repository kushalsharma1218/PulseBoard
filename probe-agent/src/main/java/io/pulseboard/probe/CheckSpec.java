package io.pulseboard.probe;

public record CheckSpec(String url, String method, int expectedStatus, int timeoutMs) {}
