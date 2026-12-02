package io.pulseboard.probe;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.grpc.ManagedChannel;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.Server;
import io.pulseboard.probe.v1.CheckRequest;
import io.pulseboard.probe.v1.CheckResponse;
import io.pulseboard.probe.v1.ProbeGrpc;
import org.junit.jupiter.api.Test;

class ProbeServiceIT {

    @Test
    void checkOverGrpcReturnsRegionAndOutcome() throws Exception {
        WireMockServer wm = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wm.start();
        wm.stubFor(get("/h").willReturn(ok()));
        Server server = InProcessServerBuilder.forName("probe-it")
                .addService(new ProbeService("eu-west", new HttpChecker(a -> true))).directExecutor().build().start();
        ManagedChannel ch = InProcessChannelBuilder.forName("probe-it").directExecutor().build();
        try {
            var stub = ProbeGrpc.newBlockingStub(ch);
            CheckResponse up = stub.check(CheckRequest.newBuilder()
                    .setUrl("http://localhost:" + wm.port() + "/h").build()); // defaults: GET, 200
            assertThat(up.getUp()).isTrue();
            assertThat(up.getRegion()).isEqualTo("eu-west");
            assertThat(up.getLatencyMs()).isGreaterThanOrEqualTo(0);

            CheckResponse down = stub.check(CheckRequest.newBuilder()
                    .setUrl("http://localhost:" + wm.port() + "/missing").build());
            assertThat(down.getUp()).isFalse();
            assertThat(down.getStatusCode()).isEqualTo(404);
        } finally {
            ch.shutdownNow();
            server.shutdownNow();
            wm.stop();
        }
    }
}
