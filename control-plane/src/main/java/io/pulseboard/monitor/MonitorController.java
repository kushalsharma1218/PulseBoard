package io.pulseboard.monitor;

import io.pulseboard.search.MonitorChanged;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/monitors")
public class MonitorController {

    private final MonitorRepository repo;
    private final ApplicationEventPublisher events;

    public MonitorController(MonitorRepository repo, ApplicationEventPublisher events) {
        this.repo = repo;
        this.events = events;
    }

    @PostMapping
    @Transactional
    public ResponseEntity<MonitorResponse> create(@AuthenticationPrincipal Jwt jwt,
                                                  @Valid @RequestBody MonitorRequest req) {
        Monitor m = new Monitor(UUID.randomUUID(), jwt.getSubject());
        m.apply(req);
        MonitorResponse saved = repo.save(m).toResponse();
        events.publishEvent(new MonitorChanged(saved.id()));
        return ResponseEntity.created(URI.create("/api/monitors/" + saved.id())).body(saved);
    }

    @GetMapping
    public List<MonitorResponse> list(@AuthenticationPrincipal Jwt jwt) {
        return repo.findAllByOwnerId(jwt.getSubject()).stream().map(Monitor::toResponse).toList();
    }

    @GetMapping("/{id}")
    public MonitorResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return owned(jwt, id).toResponse();
    }

    @PutMapping("/{id}")
    @Transactional
    public MonitorResponse update(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                                  @Valid @RequestBody MonitorRequest req) {
        Monitor m = owned(jwt, id);
        m.apply(req);
        events.publishEvent(new MonitorChanged(id));
        return m.toResponse();
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        repo.delete(owned(jwt, id));
        events.publishEvent(new MonitorChanged(id));
    }

    private Monitor owned(Jwt jwt, UUID id) {
        return repo.findByIdAndOwnerId(id, jwt.getSubject()).orElseThrow(NotFound::new);
    }

    @ResponseStatus(HttpStatus.NOT_FOUND)
    static class NotFound extends RuntimeException {}
}
