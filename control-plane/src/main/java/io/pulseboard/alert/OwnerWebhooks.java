package io.pulseboard.alert;

import io.pulseboard.monitor.UrlPolicy;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Storage and URL rules for the webhook each user can register for their own alerts. */
@Component
public class OwnerWebhooks {

    public record Webhook(String url, String secret, Instant updatedAt) {}

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final AlertProperties props;

    public OwnerWebhooks(JdbcTemplate jdbc, AlertProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    public Optional<Webhook> find(String ownerId) {
        return jdbc.query("SELECT url, secret, updated_at FROM owner_webhooks WHERE owner_id = ?",
                (rs, i) -> new Webhook(rs.getString("url"), rs.getString("secret"),
                        rs.getTimestamp("updated_at").toInstant()), ownerId).stream().findFirst();
    }

    public boolean exists(String ownerId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM owner_webhooks WHERE owner_id = ?)", Boolean.class, ownerId));
    }

    /** Saves the URL. A new webhook gets a fresh secret; changing the URL keeps the existing one. */
    public Webhook save(String ownerId, String url) {
        jdbc.update("""
                INSERT INTO owner_webhooks (owner_id, url, secret) VALUES (?, ?, ?)
                ON CONFLICT (owner_id) DO UPDATE SET url = EXCLUDED.url, updated_at = now()
                """, ownerId, url, newSecret());
        return find(ownerId).orElseThrow();
    }

    public Optional<Webhook> rotateSecret(String ownerId) {
        jdbc.update("UPDATE owner_webhooks SET secret = ?, updated_at = now() WHERE owner_id = ?",
                newSecret(), ownerId);
        return find(ownerId);
    }

    public boolean delete(String ownerId) {
        return jdbc.update("DELETE FROM owner_webhooks WHERE owner_id = ?", ownerId) > 0;
    }

    /**
     * A user webhook must be https and point at a public host, the same rule monitors follow. The address is
     * checked again on every delivery because DNS can change after this.
     */
    public boolean isAllowed(String url) {
        if (url == null || url.length() > 2048) return false;
        String scheme;
        try {
            scheme = URI.create(url).getScheme();
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (scheme == null) return false;
        scheme = scheme.toLowerCase(Locale.ROOT);
        if (props.allowPrivateWebhooks()) {
            return (scheme.equals("https") || scheme.equals("http")) && URI.create(url).getHost() != null;
        }
        return scheme.equals("https") && UrlPolicy.isSafe(url);
    }

    private static String newSecret() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return "whsec_" + HexFormat.of().formatHex(b);
    }
}
