package io.pulseboard.web;

import io.pulseboard.scheduler.ProbeProperties;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * Serves the browser app. Its routes all load the same index.html and the app picks the screen from the path.
 * A browser opening a status page link gets the page; anything asking for JSON still reaches
 * {@link io.pulseboard.status.PublicStatusController}.
 */
@Controller
public class WebController {

    private final WebProperties web;
    private final ProbeProperties probes;

    public WebController(WebProperties web, ProbeProperties probes) {
        this.web = web;
        this.probes = probes;
    }

    @GetMapping({"/", "/app", "/app/", "/app/**"})
    public String app() {
        return "forward:/index.html";
    }

    @GetMapping(value = "/status/{slug}", produces = MediaType.TEXT_HTML_VALUE)
    public String statusPage(@PathVariable String slug) {
        return "forward:/index.html";
    }

    @GetMapping(value = "/config.json", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> config() {
        List<String> regions = probes.endpoints().keySet().stream().sorted().toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noCache())
                .body(Map.of("oidcAuthority", web.oidcAuthority(), "clientId", web.clientId(), "regions", regions));
    }
}
