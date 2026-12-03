package io.pulseboard.monitor;

import io.pulseboard.net.HeaderRules;
import io.pulseboard.net.HeaderRules.Header;
import io.pulseboard.search.MonitorChanged;
import io.pulseboard.web.FieldProblem;
import java.util.ArrayList;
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
    private final HeaderVault vault;

    public MonitorController(MonitorRepository repo, ApplicationEventPublisher events, HeaderVault vault) {
        this.repo = repo;
        this.events = events;
        this.vault = vault;
    }

    @PostMapping
    @Transactional
    public ResponseEntity<MonitorResponse> create(@AuthenticationPrincipal Jwt jwt,
                                                  @Valid @RequestBody MonitorRequest req) {
        Monitor m = new Monitor(UUID.randomUUID(), jwt.getSubject());
        m.apply(req);
        applyRequestOptions(m, req);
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
        applyRequestOptions(m, req);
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

    /** Headers (merged with the saved values, then encrypted) and checks that depend on more than one field. */
    private void applyRequestOptions(Monitor m, MonitorRequest req) {
        if (req.headers() != null) {
            List<Header> saved = null;
            List<Header> merged = new ArrayList<>();
            for (MonitorRequest.HeaderInput in : req.headers()) {
                String name = in.name().trim();
                if (in.value() != null) {
                    merged.add(new Header(name, in.value()));
                    continue;
                }
                if (saved == null) saved = savedHeaders(m);
                Header old = saved.stream().filter(h -> h.name().equalsIgnoreCase(name)).findFirst()
                        .orElseThrow(() -> new FieldProblem("headers", "enter a value for the " + name + " header"));
                merged.add(new Header(name, old.value()));
            }
            String problem = HeaderRules.problem(merged);
            if (problem != null) throw new FieldProblem("headers", problem);
            if (!merged.isEmpty() && !vault.enabled()) {
                throw new FieldProblem("headers", "custom headers are turned off on this server");
            }
            m.setRequestHeaders(vault.seal(m.getId(), merged), merged.stream().map(Header::name).toList());
        }
        if ("HEAD".equals(m.getMethod()) && m.getBodyContains() != null) {
            throw new FieldProblem("bodyContains", "a HEAD request has no body to check; use GET");
        }
    }

    private List<Header> savedHeaders(Monitor m) {
        try {
            return vault.open(m.getId(), m.getRequestHeaders());
        } catch (HeaderVault.UnreadableException e) {
            throw new FieldProblem("headers", e.getMessage());
        }
    }

    private Monitor owned(Jwt jwt, UUID id) {
        return repo.findByIdAndOwnerId(id, jwt.getSubject()).orElseThrow(NotFound::new);
    }

    @ResponseStatus(HttpStatus.NOT_FOUND)
    static class NotFound extends RuntimeException {}
}
