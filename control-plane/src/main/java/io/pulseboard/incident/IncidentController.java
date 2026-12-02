package io.pulseboard.incident;

import io.pulseboard.monitor.MonitorRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/monitors/{id}/incidents")
public class IncidentController {

    private final MonitorRepository monitors;
    private final IncidentQueries incidents;

    public IncidentController(MonitorRepository monitors, IncidentQueries incidents) {
        this.monitors = monitors;
        this.incidents = incidents;
    }

    /** Most recent 100 incidents, newest first. */
    @GetMapping
    public List<IncidentQueries.IncidentView> list(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        monitors.findByIdAndOwnerId(id, jwt.getSubject())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return incidents.recent(id, 100);
    }
}
