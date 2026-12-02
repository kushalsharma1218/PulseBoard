package io.pulseboard.monitor;

import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/monitors")
public class MonitorController {

    private final MonitorRepository repo;

    public MonitorController(MonitorRepository repo) { this.repo = repo; }

    @PostMapping
    public ResponseEntity<MonitorResponse> create(@Valid @RequestBody MonitorRequest req) {
        Monitor m = new Monitor(UUID.randomUUID());
        m.apply(req);
        MonitorResponse saved = repo.save(m).toResponse();
        return ResponseEntity.created(URI.create("/api/monitors/" + saved.id())).body(saved);
    }

    @GetMapping
    public List<MonitorResponse> list() {
        return repo.findAll().stream().map(Monitor::toResponse).toList();
    }

    @GetMapping("/{id}")
    public MonitorResponse get(@PathVariable UUID id) {
        return repo.findById(id).orElseThrow(NotFound::new).toResponse();
    }

    @PutMapping("/{id}")
    @Transactional
    public MonitorResponse update(@PathVariable UUID id, @Valid @RequestBody MonitorRequest req) {
        Monitor m = repo.findById(id).orElseThrow(NotFound::new);
        m.apply(req);
        return m.toResponse();
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) {
        if (!repo.existsById(id)) throw new NotFound();
        repo.deleteById(id);
    }

    @ResponseStatus(HttpStatus.NOT_FOUND)
    static class NotFound extends RuntimeException {}
}
