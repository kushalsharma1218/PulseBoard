package io.pulseboard.probe;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class HttpCheckerTest {

    static WireMockServer wm;
    static HttpChecker open;   // allows loopback so WireMock is reachable
    static HttpChecker strict; // production policy

    @BeforeAll
    static void start() {
        wm = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wm.start();
        open = new HttpChecker(a -> true);
        strict = new HttpChecker(io.pulseboard.net.AddressPolicy::isPublic);
    }

    @AfterAll
    static void stop() { wm.stop(); }

    private String url(String path) { return "http://localhost:" + wm.port() + path; }

    @Test
    void status200IsUp() {
        wm.stubFor(get("/ok").willReturn(ok()));
        var r = open.check(new CheckSpec(url("/ok"), "GET", 200, 5000));
        assertThat(r.up()).isTrue();
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.error()).isEmpty();
    }

    @Test
    void status500IsDown() {
        wm.stubFor(get("/boom").willReturn(serverError()));
        var r = open.check(new CheckSpec(url("/boom"), "GET", 200, 5000));
        assertThat(r.up()).isFalse();
        assertThat(r.statusCode()).isEqualTo(500);
        assertThat(r.error()).contains("unexpected status 500");
    }

    @Test
    void expectedNon200StatusIsUp() {
        wm.stubFor(get("/created").willReturn(status(204)));
        assertThat(open.check(new CheckSpec(url("/created"), "GET", 204, 5000)).up()).isTrue();
    }

    @Test
    void timeoutIsDownNotException() {
        wm.stubFor(get("/slow").willReturn(ok().withFixedDelay(2000)));
        var r = open.check(new CheckSpec(url("/slow"), "GET", 200, 300));
        assertThat(r.up()).isFalse();
        assertThat(r.error()).isNotBlank();
    }

    @Test
    void dnsFailureIsDown() {
        var r = open.check(new CheckSpec("http://no-such-host.invalid/", "GET", 200, 3000));
        assertThat(r.up()).isFalse();
        assertThat(r.error()).isNotBlank();
    }

    @Test
    void loopbackIsBlockedByStrictPolicy() {
        wm.stubFor(get("/secret").willReturn(ok()));
        var r = strict.check(new CheckSpec(url("/secret"), "GET", 200, 3000));
        assertThat(r.up()).isFalse();
        assertThat(r.error()).contains("blocked address");
        wm.verify(0, getRequestedFor(urlEqualTo("/secret")));
    }

    @Test
    void garbageUrlIsDownNotException() {
        assertThat(open.check(new CheckSpec("::::", "GET", 200, 1000)).up()).isFalse();
    }
}
