package io.pulseboard.probe;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.pulseboard.net.HeaderRules.Header;
import java.util.List;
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

    private static CheckSpec spec(String url, List<Header> headers, String bodyContains, int slowAfterMs) {
        return new CheckSpec(url, "GET", 200, 3000, headers, bodyContains, slowAfterMs);
    }

    @Test
    void customHeadersAreSent() {
        wm.stubFor(get("/auth").withHeader("X-Api-Key", equalTo("k-123")).willReturn(ok()));
        wm.stubFor(get("/auth").withHeader("X-Api-Key", absent()).willReturn(unauthorized()));
        var r = open.check(spec(url("/auth"), List.of(new Header("X-Api-Key", "k-123")), "", 0));
        assertThat(r.up()).isTrue();
    }

    @Test
    void redirectsAreNotFollowedWhenHeadersAreSet() {
        wm.stubFor(get("/hop").willReturn(temporaryRedirect("/landing")));
        wm.stubFor(get("/landing").willReturn(ok()));
        var r = open.check(spec(url("/hop"), List.of(new Header("Authorization", "Bearer t")), "", 0));
        assertThat(r.up()).isFalse();
        assertThat(r.statusCode()).isEqualTo(302);
        wm.verify(0, getRequestedFor(urlEqualTo("/landing")));
        // without headers the redirect is still followed
        assertThat(open.check(spec(url("/hop"), List.of(), "", 0)).up()).isTrue();
    }

    @Test
    void reservedAndMalformedHeadersAreRefused() {
        wm.stubFor(get("/h").willReturn(ok()));
        assertThat(open.check(spec(url("/h"), List.of(new Header("Host", "internal")), "", 0)).error())
                .contains("cannot be set");
        assertThat(open.check(spec(url("/h"), List.of(new Header("X-A", "a\r\nX-B: b")), "", 0)).error())
                .contains("line breaks");
        assertThat(open.check(spec(url("/h"), List.of(new Header("bad name", "v")), "", 0)).error())
                .contains("not a valid header name");
        wm.verify(0, getRequestedFor(urlEqualTo("/h")));
    }

    @Test
    void bodyMustContainExpectedText() {
        wm.stubFor(get("/body").willReturn(okJson("{\"status\":\"ok\",\"db\":\"up\"}")));
        assertThat(open.check(spec(url("/body"), List.of(), "\"db\":\"up\"", 0)).up()).isTrue();
        var r = open.check(spec(url("/body"), List.of(), "\"db\":\"down\"", 0));
        assertThat(r.up()).isFalse();
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.error()).isEqualTo("response did not contain the expected text");
    }

    @Test
    void bodyCheckOnlyReadsTheFirstMegabyte() {
        String big = "x".repeat(HttpChecker.MAX_BODY_BYTES) + "needle";
        wm.stubFor(get("/big").willReturn(ok(big)));
        assertThat(open.check(spec(url("/big"), List.of(), "needle", 0)).up()).isFalse();
    }

    @Test
    void slowResponseIsDown() {
        wm.stubFor(get("/lag").willReturn(ok().withFixedDelay(400)));
        var r = open.check(spec(url("/lag"), List.of(), "", 100));
        assertThat(r.up()).isFalse();
        assertThat(r.error()).startsWith("slow response:").endsWith("limit 100 ms");
        assertThat(open.check(spec(url("/lag"), List.of(), "", 2000)).up()).isTrue();
    }

    @Test
    void tricklingBodyIsCutOffAtTheDeadline() {
        // 200 chunks, 20 ms apart: about 4 s in all, each gap well under the socket timeout
        wm.stubFor(get("/trickle").willReturn(ok("a".repeat(200)).withChunkedDribbleDelay(200, 4000)));
        long start = System.nanoTime();
        var r = open.check(new CheckSpec(url("/trickle"), "GET", 200, 1000, List.of(), "never", 0));
        assertThat(r.up()).isFalse();
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(2500);
    }

    @Test
    void garbageUrlIsDownNotException() {
        assertThat(open.check(new CheckSpec("::::", "GET", 200, 1000)).up()).isFalse();
    }
}
