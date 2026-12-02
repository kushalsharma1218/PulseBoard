package io.pulseboard.probe;

import io.grpc.stub.StreamObserver;
import io.pulseboard.probe.v1.CheckRequest;
import io.pulseboard.probe.v1.CheckResponse;
import io.pulseboard.probe.v1.ProbeGrpc;

public class ProbeService extends ProbeGrpc.ProbeImplBase {

    private final String region;
    private final HttpChecker checker;

    private final AgentMetrics metrics;   // null = no metrics (tests)

    public ProbeService(String region, HttpChecker checker) { this(region, checker, null); }

    public ProbeService(String region, HttpChecker checker, AgentMetrics metrics) {
        this.region = region;
        this.checker = checker;
        this.metrics = metrics;
    }

    @Override
    public void check(CheckRequest req, StreamObserver<CheckResponse> out) {
        String method = req.getMethod().isBlank() ? "GET" : req.getMethod().toUpperCase();
        int expected = req.getExpectedStatus() == 0 ? 200 : req.getExpectedStatus();
        CheckOutcome o = checker.check(new CheckSpec(req.getUrl(), method, expected, req.getTimeoutMs()));
        if (metrics != null) metrics.record(o.up(), o.latencyMs());
        out.onNext(CheckResponse.newBuilder()
                .setUp(o.up()).setStatusCode(o.statusCode()).setLatencyMs(o.latencyMs())
                .setError(o.error()).setRegion(region).build());
        out.onCompleted();
    }
}
