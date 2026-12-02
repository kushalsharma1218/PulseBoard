package io.pulseboard.probe;

import static org.assertj.core.api.Assertions.assertThat;

import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.pulseboard.probe.v1.CheckRequest;
import io.pulseboard.probe.v1.ProbeGrpc;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Real Spring wiring + real Netty server + production (strict) SSRF policy. */
@SpringBootTest(properties = {"probe.grpc-port=0", "probe.region=ap-south", "probe.allow-plaintext=true"})
class ProbeAgentContextIT {

    @Autowired GrpcServerLifecycle server;

    @Test
    void serverStartsAndBlocksLoopbackTargets() {
        assertThat(server.port()).isPositive();
        ManagedChannel ch = ManagedChannelBuilder.forAddress("localhost", server.port()).usePlaintext().build();
        try {
            var r = ProbeGrpc.newBlockingStub(ch)
                    .check(CheckRequest.newBuilder().setUrl("http://127.0.0.1:1/").setTimeoutMs(1000).build());
            assertThat(r.getUp()).isFalse();
            assertThat(r.getRegion()).isEqualTo("ap-south");
            assertThat(r.getError()).contains("blocked address");
        } finally {
            ch.shutdownNow();
        }
    }
}
