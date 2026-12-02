package io.pulseboard.status;

import io.pulseboard.history.ResultStore;
import io.pulseboard.scheduler.CheckResult;
import io.pulseboard.status.StatusPageView.MonitorStatus;
import io.pulseboard.status.StatusPageView.State;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class StatusService {

    /** A latest result older than this says nothing about "now". */
    static final Duration FRESHNESS = Duration.ofMinutes(10);

    private record Cached(StatusPageView view, long expiresAtMillis) {}

    private final JdbcTemplate jdbc;
    private final ResultStore results;
    private final StatusProperties props;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public StatusService(JdbcTemplate jdbc, ResultStore results, StatusProperties props) {
        this.jdbc = jdbc;
        this.results = results;
        this.props = props;
    }

    public Optional<StatusPageView> view(String slug) {
        long now = System.currentTimeMillis();
        Cached c = cache.get(slug);
        if (c != null && c.expiresAtMillis() > now) return Optional.of(c.view());
        Optional<StatusPageView> built = build(slug);
        if (props.cacheSeconds() > 0) {
            built.ifPresentOrElse(v -> cache.put(slug, new Cached(v, now + props.cacheSeconds() * 1000L)),
                    () -> cache.remove(slug));
        }
        return built;
    }

    public void invalidate(String slug) { cache.remove(slug); }

    private Optional<StatusPageView> build(String slug) {
        var page = jdbc.queryForList("SELECT id, title FROM status_pages WHERE slug = ?", slug);
        if (page.isEmpty()) return Optional.empty();
        UUID pageId = (UUID) page.get(0).get("id");

        var rows = jdbc.queryForList("SELECT m.id, m.name, m.enabled FROM status_page_monitors pm "
                + "JOIN monitors m ON m.id = pm.monitor_id WHERE pm.page_id = ? ORDER BY pm.position, m.name", pageId);
        Set<UUID> open = openIncidents(rows.stream().map(r -> (UUID) r.get("id")).toList());

        Instant now = Instant.now();
        List<MonitorStatus> monitors = new ArrayList<>();
        for (var r : rows) {
            UUID id = (UUID) r.get("id");
            String name = (String) r.get("name");
            if (!(Boolean) r.get("enabled")) {
                monitors.add(new MonitorStatus(name, State.UNKNOWN, null));
                continue;
            }
            List<CheckResult> latest = results.history(id, now.minus(FRESHNESS), now, 1);
            Instant at = latest.isEmpty() ? null : latest.get(0).checkedAt();
            State state = open.contains(id) ? State.DOWN
                    : latest.isEmpty() ? State.UNKNOWN
                    : latest.get(0).up() ? State.UP : State.DEGRADED;
            monitors.add(new MonitorStatus(name, state, at));
        }
        return Optional.of(new StatusPageView(slug, (String) page.get(0).get("title"),
                StatusPageView.overall(monitors), monitors, now));
    }

    private Set<UUID> openIncidents(List<UUID> monitorIds) {
        if (monitorIds.isEmpty()) return Set.of();
        String in = monitorIds.stream().map(i -> "?").collect(Collectors.joining(","));
        return Set.copyOf(jdbc.queryForList("SELECT DISTINCT monitor_id FROM incidents WHERE status = 'OPEN' "
                + "AND monitor_id IN (" + in + ")", UUID.class, monitorIds.toArray()));
    }

    /** Owner of a page, for per-owner live-viewer budgets. */
    public Optional<String> ownerOf(String slug) {
        return jdbc.queryForList("SELECT owner_id FROM status_pages WHERE slug = ?", String.class, slug)
                .stream().findFirst();
    }

    /** Slugs of all pages that show this monitor. */
    public List<String> slugsShowing(UUID monitorId) {
        return jdbc.queryForList("SELECT DISTINCT p.slug FROM status_pages p JOIN status_page_monitors pm "
                + "ON pm.page_id = p.id WHERE pm.monitor_id = ?", String.class, monitorId);
    }
}
