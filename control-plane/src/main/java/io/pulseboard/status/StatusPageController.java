package io.pulseboard.status;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Owner-facing management of public status pages. */
@RestController
@RequestMapping("/api/status-pages")
public class StatusPageController {

    public record CreateRequest(
            @NotBlank @Pattern(regexp = "^[a-z0-9][a-z0-9-]{1,61}[a-z0-9]$", message = "3-63 chars: a-z, 0-9, '-'") String slug,
            @NotBlank @Size(max = 100) String title,
            @NotEmpty @Size(max = 50) List<UUID> monitorIds) {}

    public record PageSummary(String slug, String title, String url) {}

    private final JdbcTemplate jdbc;
    private final StatusService service;
    private final StatusProperties props;

    public StatusPageController(JdbcTemplate jdbc, StatusService service, StatusProperties props) {
        this.jdbc = jdbc;
        this.service = service;
        this.props = props;
    }

    @PostMapping
    @Transactional
    public ResponseEntity<PageSummary> create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody CreateRequest req) {
        List<UUID> ids = req.monitorIds().stream().distinct().toList();
        String in = ids.stream().map(i -> "?").collect(Collectors.joining(","));
        Object[] args = new Object[ids.size() + 1];
        for (int i = 0; i < ids.size(); i++) args[i] = ids.get(i);
        args[ids.size()] = jwt.getSubject();
        Integer owned = jdbc.queryForObject("SELECT count(*) FROM monitors WHERE id IN (" + in + ") AND owner_id = ?",
                Integer.class, args);
        if (owned == null || owned != ids.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown monitor in monitorIds");
        }
        Integer pages = jdbc.queryForObject("SELECT count(*) FROM status_pages WHERE owner_id = ?", Integer.class,
                jwt.getSubject());
        if (pages != null && pages >= props.maxPagesPerOwner()) {   // soft limit: concurrent creates may pass it by a few
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "status page limit reached (" + props.maxPagesPerOwner() + ")");
        }
        UUID pageId = UUID.randomUUID();
        try {
            jdbc.update("INSERT INTO status_pages (id, slug, title, owner_id) VALUES (?,?,?,?)",
                    pageId, req.slug(), req.title(), jwt.getSubject());
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "slug already taken");
        }
        for (int i = 0; i < ids.size(); i++) {
            jdbc.update("INSERT INTO status_page_monitors (page_id, monitor_id, position) VALUES (?,?,?)",
                    pageId, ids.get(i), i);
        }
        return ResponseEntity.created(URI.create("/status/" + req.slug()))
                .body(new PageSummary(req.slug(), req.title(), "/status/" + req.slug()));
    }

    @GetMapping
    public List<PageSummary> list(@AuthenticationPrincipal Jwt jwt) {
        return jdbc.query("SELECT slug, title FROM status_pages WHERE owner_id = ? ORDER BY created_at DESC",
                (rs, i) -> new PageSummary(rs.getString("slug"), rs.getString("title"), "/status/" + rs.getString("slug")),
                jwt.getSubject());
    }

    @DeleteMapping("/{slug}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Jwt jwt, @PathVariable String slug) {
        int n = jdbc.update("DELETE FROM status_pages WHERE slug = ? AND owner_id = ?", slug, jwt.getSubject());
        if (n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        service.invalidate(slug);
    }
}
