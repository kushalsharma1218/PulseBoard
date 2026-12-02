package io.pulseboard.monitor;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class UrlPolicyTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "http://localhost/x", "http://127.0.0.1/", "http://[::1]/", "http://10.1.2.3/", "http://192.168.0.5/",
            "http://172.16.0.1/", "http://169.254.169.254/latest/meta-data", "http://0.0.0.0/",
            "http://100.64.0.1/", "http://[fd00::1]/", "http://2130706433/", "http://0x7f000001/",
            "http://user:pass@example.com/", "http://db.internal/", "http://printer.local/",
            "ftp://example.com/", "http://224.0.0.1/", "http://localhost./", "http://LOCALHOST../",
            "http://foo.internal./", "http://[::ffff:127.0.0.1]/", "http://[64:ff9b::7f00:1]/",
            "http://[2002:7f00:1::]/"})
    void rejectsUnsafe(String url) {
        assertThat(UrlPolicy.isSafe(url)).as(url).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://example.com", "http://example.org:8080/health?x=1", "https://8.8.8.8/",
            "https://sub.domain.example.co.uk/path"})
    void acceptsPublic(String url) {
        assertThat(UrlPolicy.isSafe(url)).as(url).isTrue();
    }
}
