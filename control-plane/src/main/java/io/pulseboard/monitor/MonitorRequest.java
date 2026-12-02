package io.pulseboard.monitor;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

public record MonitorRequest(
        @NotBlank @Size(max = 200) String name,
        @NotBlank @Size(max = 2048) @SafeUrl @Pattern(regexp = "^https?://[^\\s/$.?#].[^\\s]*$", message = "must be an http(s) URL") String url,
        @Pattern(regexp = "(?i)GET|HEAD|POST|PUT", message = "unsupported method") String method,
        @Min(100) @Max(599) Integer expectedStatus,
        @Min(10) @Max(86400) Integer intervalSeconds,
        List<@NotBlank String> regions,
        Boolean enabled) {}
