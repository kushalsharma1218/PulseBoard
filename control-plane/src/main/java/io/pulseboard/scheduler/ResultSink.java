package io.pulseboard.scheduler;

/** Receives check results that passed the fencing check. Feature 5 replaces the default with Kafka. */
public interface ResultSink {
    void accept(CheckResult result);
}
