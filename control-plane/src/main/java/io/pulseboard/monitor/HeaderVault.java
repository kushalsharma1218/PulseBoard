package io.pulseboard.monitor;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.pulseboard.net.HeaderRules.Header;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Encrypts the custom request headers of a monitor before they are stored, since they usually hold API keys
 * or tokens. AES-256-GCM, with the monitor id as associated data so a stored value cannot be moved to
 * another monitor.
 *
 * <p>The key comes from {@code MONITOR_SECRETS_KEY} (32 bytes, base64). Without it, monitors cannot have
 * custom headers. Stored values start with {@code v1:} so the key can be rotated later.
 */
@Component
public class HeaderVault {

    private static final String PREFIX = "v1:";
    private static final int IV_BYTES = 12;
    private static final TypeReference<List<Header>> HEADERS = new TypeReference<>() {};

    private final SecretKeySpec key;
    private final ObjectMapper json = new ObjectMapper();
    private final SecureRandom random = new SecureRandom();

    public HeaderVault(@Value("${pulseboard.monitors.secrets-key:}") String base64Key) {
        if (base64Key == null || base64Key.isBlank()) {
            this.key = null;
            return;
        }
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(base64Key.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("MONITOR_SECRETS_KEY is not valid base64");
        }
        if (raw.length != 32) throw new IllegalStateException("MONITOR_SECRETS_KEY must be 32 bytes (base64)");
        this.key = new SecretKeySpec(raw, "AES");
    }

    public boolean enabled() { return key != null; }

    public String seal(UUID monitorId, List<Header> headers) {
        if (headers.isEmpty()) return null;
        if (key == null) throw new IllegalStateException("no MONITOR_SECRETS_KEY configured");
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            c.updateAAD(monitorId.toString().getBytes(StandardCharsets.UTF_8));
            byte[] sealed = c.doFinal(json.writeValueAsBytes(headers));
            byte[] out = new byte[IV_BYTES + sealed.length];
            System.arraycopy(iv, 0, out, 0, IV_BYTES);
            System.arraycopy(sealed, 0, out, IV_BYTES, sealed.length);
            return PREFIX + Base64.getEncoder().encodeToString(out);
        } catch (Exception e) {
            throw new IllegalStateException("cannot encrypt headers", e);
        }
    }

    /** Throws {@link UnreadableException} when the value cannot be decrypted, for example after a key change. */
    public List<Header> open(UUID monitorId, String stored) {
        if (stored == null || stored.isBlank()) return List.of();
        if (key == null || !stored.startsWith(PREFIX)) throw new UnreadableException();
        try {
            byte[] in = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, in, 0, IV_BYTES));
            c.updateAAD(monitorId.toString().getBytes(StandardCharsets.UTF_8));
            return json.readValue(c.doFinal(in, IV_BYTES, in.length - IV_BYTES), HEADERS);
        } catch (GeneralSecurityException | IllegalArgumentException | java.io.IOException e) {
            throw new UnreadableException();
        }
    }

    public static class UnreadableException extends RuntimeException {
        UnreadableException() { super("the saved headers cannot be decrypted; save them again"); }
    }
}
