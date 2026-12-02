package io.pulseboard.status;

import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Unauthenticated. Anything reachable here must be cheap, bounded and free of private data. */
@RestController
public class PublicStatusController {

    static final Pattern SLUG = Pattern.compile("^[a-z0-9][a-z0-9-]{1,61}[a-z0-9]$");

    private final StatusService service;
    private final StatusStreams streams;

    public PublicStatusController(StatusService service, StatusStreams streams) {
        this.service = service;
        this.streams = streams;
    }

    @GetMapping("/status/{slug}")
    public StatusPageView page(@PathVariable String slug) {
        return service.view(valid(slug)).orElseThrow(PublicStatusController::notFound);
    }

    @GetMapping(value = "/status/{slug}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@PathVariable String slug, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("X-Accel-Buffering", "no");   // keep nginx-style proxies from buffering the stream
        return streams.subscribe(valid(slug));
    }

    /**
     * The stream endpoint only produces text/event-stream, so the default error rendering cannot answer a
     * client that sent "Accept: text/event-stream". Answer rejections (404, 503) explicitly as JSON.
     */
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> rejected(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode()).contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", e.getReason() == null ? e.getStatusCode().toString() : e.getReason()));
    }

    private static String valid(String slug) {
        if (!SLUG.matcher(slug).matches()) throw notFound();
        return slug;
    }

    private static ResponseStatusException notFound() { return new ResponseStatusException(HttpStatus.NOT_FOUND); }
}
