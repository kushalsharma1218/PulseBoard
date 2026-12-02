package io.pulseboard.incident;

import io.pulseboard.scheduler.CheckResult;
import java.time.Instant;

/** Input of the incident processor: either a windowed failure count or a raw check result. */
public record Signal(Kind kind, long failures, Instant at, CheckResult result) {

    public enum Kind { FAILURES, RESULT }

    static Signal failures(long count, Instant windowEnd) { return new Signal(Kind.FAILURES, count, windowEnd, null); }

    static Signal result(CheckResult r) { return new Signal(Kind.RESULT, 0, r.checkedAt(), r); }
}
