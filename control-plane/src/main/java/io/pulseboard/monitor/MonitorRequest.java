package io.pulseboard.monitor;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * Create or update a monitor. On update, fields left out (null) keep their current value.
 *
 * @param headers      replaces the custom request headers; a header given without a value keeps its saved value
 * @param bodyContains text the response body must contain; empty removes the check
 * @param slowAfterMs  a response slower than this counts as down; 0 removes the limit
 */
public record MonitorRequest(
        @NotBlank @Size(max = 200) String name,
        @NotBlank @Size(max = 2048) @SafeUrl @Pattern(regexp = "^https?://[^\s/$.?#].[^\s]*$", message = "must be an http(s) URL") String url,
        @Pattern(regexp = "(?i)GET|HEAD|POST|PUT", message = "unsupported method") String method,
        @Min(100) @Max(599) Integer expectedStatus,
        @Min(10) @Max(86400) Integer intervalSeconds,
        List<@NotBlank String> regions,
        Boolean enabled,
        @Size(max = 10, message = "can have at most 10 entries") List<@Valid HeaderInput> headers,
        @Size(max = 500) String bodyContains,
        @Min(0) @Max(value = 10000, message = "must be at most 10000 ms, the check timeout") Integer slowAfterMs) {

    public record HeaderInput(@NotBlank String name, String value) {}

    public MonitorRequest(String name, String url, String method, Integer expectedStatus, Integer intervalSeconds,
                          List<String> regions, Boolean enabled) {
        this(name, url, method, expectedStatus, intervalSeconds, regions, enabled, null, null, null);
    }
}
