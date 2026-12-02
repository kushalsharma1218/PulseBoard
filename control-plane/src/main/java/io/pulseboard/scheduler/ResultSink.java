package io.pulseboard.scheduler;

/** Receives check results that passed the fencing check. The default implementation publishes them to Kafka. */
public interface ResultSink {
    void accept(CheckResult result);
}
