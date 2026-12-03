package io.pulseboard.web;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

/** Gives API errors a body people can act on: {"error": "...", "fields": {"url": "..."}}. */
@RestControllerAdvice(basePackages = {"io.pulseboard.monitor", "io.pulseboard.status", "io.pulseboard.alert",
        "io.pulseboard.history", "io.pulseboard.incident"})
public class ApiErrors {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Map<String, Object>> invalid(MethodArgumentNotValidException e) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (FieldError f : e.getBindingResult().getFieldErrors()) fields.putIfAbsent(f.getField(), f.getDefaultMessage());
        String summary = fields.entrySet().stream().findFirst()
                .map(f -> f.getKey() + " " + f.getValue()).orElse("invalid request");
        return ResponseEntity.badRequest().body(Map.of("error", summary, "fields", fields));
    }

    @ExceptionHandler(FieldProblem.class)
    ResponseEntity<Map<String, Object>> field(FieldProblem e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage(), "fields", Map.of(e.field(), e.getMessage())));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, Object>> status(ResponseStatusException e) {
        String reason = e.getReason() != null ? e.getReason()
                : HttpStatus.valueOf(e.getStatusCode().value()).getReasonPhrase().toLowerCase();
        return ResponseEntity.status(e.getStatusCode()).body(Map.of("error", reason));
    }
}
