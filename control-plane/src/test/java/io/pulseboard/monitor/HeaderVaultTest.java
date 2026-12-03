package io.pulseboard.monitor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.pulseboard.net.HeaderRules.Header;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HeaderVaultTest {

    static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);
    static final String OTHER_KEY = Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes());

    final HeaderVault vault = new HeaderVault(KEY);
    final UUID id = UUID.randomUUID();
    final List<Header> headers = List.of(new Header("Authorization", "Bearer s3cret-token"), new Header("X-Env", "prod"));

    @Test
    void roundTrip() {
        String sealed = vault.seal(id, headers);
        assertThat(sealed).startsWith("v1:").doesNotContain("s3cret").doesNotContain("Authorization");
        assertThat(vault.open(id, sealed)).isEqualTo(headers);
    }

    @Test
    void eachSealIsDifferent() {
        assertThat(vault.seal(id, headers)).isNotEqualTo(vault.seal(id, headers));
    }

    @Test
    void valueSealedForOneMonitorCannotBeOpenedForAnother() {
        String sealed = vault.seal(id, headers);
        assertThatThrownBy(() -> vault.open(UUID.randomUUID(), sealed)).isInstanceOf(HeaderVault.UnreadableException.class);
    }

    @Test
    void anotherKeyCannotOpenIt() {
        String sealed = vault.seal(id, headers);
        assertThatThrownBy(() -> new HeaderVault(OTHER_KEY).open(id, sealed))
                .isInstanceOf(HeaderVault.UnreadableException.class);
        assertThatThrownBy(() -> new HeaderVault("").open(id, sealed))
                .isInstanceOf(HeaderVault.UnreadableException.class);
    }

    @Test
    void tamperingIsDetected() {
        String sealed = vault.seal(id, headers);
        char last = sealed.charAt(sealed.length() - 3);
        String tampered = sealed.substring(0, sealed.length() - 3) + (last == 'A' ? 'B' : 'A') + sealed.substring(sealed.length() - 2);
        assertThatThrownBy(() -> vault.open(id, tampered)).isInstanceOf(HeaderVault.UnreadableException.class);
    }

    @Test
    void nothingStoredMeansNoHeaders() {
        assertThat(vault.seal(id, List.of())).isNull();
        assertThat(vault.open(id, null)).isEmpty();
        assertThat(new HeaderVault("").open(id, null)).isEmpty();
    }

    @Test
    void badKeysAreRejectedAtStartup() {
        assertThatThrownBy(() -> new HeaderVault("CHANGE_ME")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new HeaderVault(Base64.getEncoder().encodeToString(new byte[16])))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void headerValuesNeverAppearInToString() {
        assertThat(headers.toString()).doesNotContain("s3cret");
    }
}
