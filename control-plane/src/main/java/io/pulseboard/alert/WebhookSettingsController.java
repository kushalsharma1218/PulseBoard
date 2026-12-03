package io.pulseboard.alert;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/**
 * Lets each user point alerts for their own monitors at a webhook of their choice.
 *
 * <p>The signing secret is generated here and only returned when the webhook is first created or the secret
 * is rotated, so it never shows up in later reads.
 */
@RestController
@RequestMapping("/api/alert-webhook")
public class WebhookSettingsController {

    public record WebhookRequest(@NotBlank String url) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record WebhookResponse(String url, String secret, Instant updatedAt) {}

    private final OwnerWebhooks webhooks;

    public WebhookSettingsController(OwnerWebhooks webhooks) {
        this.webhooks = webhooks;
    }

    @GetMapping
    public WebhookResponse get(@AuthenticationPrincipal Jwt jwt) {
        var w = webhooks.find(jwt.getSubject()).orElseThrow(WebhookSettingsController::notFound);
        return new WebhookResponse(w.url(), null, w.updatedAt());
    }

    @PutMapping
    public ResponseEntity<WebhookResponse> put(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody WebhookRequest req) {
        String url = req.url().trim();
        if (!webhooks.isAllowed(url)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "the address must use https and point at a public host");
        }
        boolean created = !webhooks.exists(jwt.getSubject());
        var w = webhooks.save(jwt.getSubject(), url);
        return created
                ? ResponseEntity.status(HttpStatus.CREATED).body(new WebhookResponse(w.url(), w.secret(), w.updatedAt()))
                : ResponseEntity.ok(new WebhookResponse(w.url(), null, w.updatedAt()));
    }

    @PostMapping("/rotate-secret")
    public WebhookResponse rotate(@AuthenticationPrincipal Jwt jwt) {
        var w = webhooks.rotateSecret(jwt.getSubject()).orElseThrow(WebhookSettingsController::notFound);
        return new WebhookResponse(w.url(), w.secret(), w.updatedAt());
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Jwt jwt) {
        if (!webhooks.delete(jwt.getSubject())) throw notFound();
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "no webhook registered");
    }
}
