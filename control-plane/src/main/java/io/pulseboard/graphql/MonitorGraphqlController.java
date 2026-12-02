package io.pulseboard.graphql;

import io.pulseboard.history.ResultStore;
import io.pulseboard.incident.IncidentQueries;
import io.pulseboard.monitor.Monitor;
import io.pulseboard.monitor.MonitorRepository;
import io.pulseboard.monitor.MonitorResponse;
import io.pulseboard.scheduler.CheckResult;
import io.pulseboard.search.MonitorIndexer;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.graphql.data.method.annotation.SchemaMapping;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Controller;

/** Every field is scoped to the authenticated owner; ids that are not yours behave as if they do not exist. */
@Controller
public class MonitorGraphqlController {

    static final int MAX_LIST = 100, MAX_SEARCH = 50, MAX_INCIDENTS = 50, MAX_QUERY_CHARS = 200;
    static final Duration LATEST_WINDOW = Duration.ofHours(24);

    private final MonitorRepository monitors;
    private final MonitorIndexer indexer;
    private final ResultStore results;
    private final IncidentQueries incidents;

    public MonitorGraphqlController(MonitorRepository monitors, MonitorIndexer indexer, ResultStore results,
                                    IncidentQueries incidents) {
        this.monitors = monitors;
        this.indexer = indexer;
        this.results = results;
        this.incidents = incidents;
    }

    @QueryMapping
    public List<MonitorResponse> monitors(@AuthenticationPrincipal Jwt jwt, @Argument int limit, @Argument int offset) {
        return monitors.findAllByOwnerId(jwt.getSubject()).stream()
                .map(Monitor::toResponse)
                .sorted(Comparator.comparing(MonitorResponse::createdAt).reversed())
                .skip(Math.max(0, offset)).limit(clamp(limit, 1, MAX_LIST)).toList();
    }

    @QueryMapping
    public MonitorResponse monitor(@AuthenticationPrincipal Jwt jwt, @Argument UUID id) {
        return monitors.findByIdAndOwnerId(id, jwt.getSubject()).map(Monitor::toResponse).orElse(null);
    }

    @QueryMapping
    public List<MonitorResponse> searchMonitors(@AuthenticationPrincipal Jwt jwt, @Argument String query,
                                                @Argument int limit) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw new IllegalArgumentException("query must not be blank");
        if (q.length() > MAX_QUERY_CHARS) throw new IllegalArgumentException("query is limited to " + MAX_QUERY_CHARS + " characters");
        List<UUID> ids = indexer.search(jwt.getSubject(), q, clamp(limit, 1, MAX_SEARCH));
        // Postgres is the source of truth: drops stale index entries and re-checks ownership.
        Map<UUID, Monitor> byId = monitors.findAllById(ids).stream()
                .filter(m -> jwt.getSubject().equals(m.getOwnerId()))
                .collect(Collectors.toMap(Monitor::getId, Function.identity()));
        return ids.stream().map(byId::get).filter(java.util.Objects::nonNull).map(Monitor::toResponse).toList();
    }

    @SchemaMapping(typeName = "Monitor")
    public CheckResult latestResult(MonitorResponse monitor) {
        Instant now = Instant.now();
        List<CheckResult> latest = results.history(monitor.id(), now.minus(LATEST_WINDOW), now, 1);
        return latest.isEmpty() ? null : latest.get(0);
    }

    @SchemaMapping(typeName = "Monitor")
    public List<IncidentQueries.IncidentView> incidents(MonitorResponse monitor, @Argument int limit) {
        return incidents.recent(monitor.id(), clamp(limit, 1, MAX_INCIDENTS));
    }

    private static int clamp(int v, int min, int max) { return Math.max(min, Math.min(max, v)); }
}
