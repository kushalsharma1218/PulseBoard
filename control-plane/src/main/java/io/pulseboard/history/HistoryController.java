package io.pulseboard.history;

import io.pulseboard.monitor.MonitorRepository;
import io.pulseboard.scheduler.CheckResult;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/monitors/{id}/history")
public class HistoryController {

    static final Duration MAX_RANGE = Duration.ofDays(31);
    static final int MAX_LIMIT = 1000;

    private final MonitorRepository monitors;
    private final ResultStore store;

    public HistoryController(MonitorRepository monitors, ResultStore store) {
        this.monitors = monitors;
        this.store = store;
    }

    @GetMapping
    public List<CheckResult> history(
            @AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(defaultValue = "100") int limit) {
        monitors.findByIdAndOwnerId(id, jwt.getSubject())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        Instant end = to != null ? to : Instant.now();
        Instant start = from != null ? from : end.minus(Duration.ofHours(24));
        if (!start.isBefore(end)) bad("'from' must be before 'to'");
        if (Duration.between(start, end).compareTo(MAX_RANGE) > 0) bad("range is limited to 31 days");
        if (limit < 1 || limit > MAX_LIMIT) bad("limit must be between 1 and " + MAX_LIMIT);
        return store.history(id, start, end, limit);
    }

    private static void bad(String msg) {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }
}
