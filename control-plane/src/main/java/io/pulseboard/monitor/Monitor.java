package io.pulseboard.monitor;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "monitors")
public class Monitor {

    @Id private UUID id;
    private String name;
    private String url;
    private String method = "GET";
    @Column(name = "expected_status") private int expectedStatus = 200;
    @Column(name = "interval_seconds") private int intervalSeconds = 30;
    private String regions = "us-east";
    private boolean enabled = true;
    @Column(name = "owner_id") private String ownerId;
    @Column(name = "created_at") private Instant createdAt = Instant.now();
    /** Encrypted by {@link HeaderVault}; never read it directly. */
    @Column(name = "request_headers") private String requestHeaders;
    @Column(name = "request_header_names") private String requestHeaderNames;
    @Column(name = "body_contains") private String bodyContains;
    @Column(name = "slow_after_ms") private Integer slowAfterMs;

    protected Monitor() {}

    public Monitor(UUID id, String ownerId) { this.id = id; this.ownerId = ownerId; }

    public String getOwnerId() { return ownerId; }

    public void apply(MonitorRequest r) {
        this.name = r.name();
        this.url = r.url();
        if (r.method() != null) this.method = r.method().toUpperCase();
        if (r.expectedStatus() != null) this.expectedStatus = r.expectedStatus();
        if (r.intervalSeconds() != null) this.intervalSeconds = r.intervalSeconds();
        if (r.regions() != null && !r.regions().isEmpty()) this.regions = String.join(",", r.regions());
        if (r.enabled() != null) this.enabled = r.enabled();
        if (r.bodyContains() != null) this.bodyContains = r.bodyContains().isEmpty() ? null : r.bodyContains();
        if (r.slowAfterMs() != null) this.slowAfterMs = r.slowAfterMs() == 0 ? null : r.slowAfterMs();
    }

    /** Stores the sealed headers and their names; both null when there are none. */
    public void setRequestHeaders(String sealed, List<String> names) {
        this.requestHeaders = sealed;
        this.requestHeaderNames = names.isEmpty() ? null : String.join(",", names);
    }

    public MonitorResponse toResponse() {
        return new MonitorResponse(id, name, url, method, expectedStatus, intervalSeconds,
                Arrays.asList(regions.split(",")), enabled, createdAt, headerNames(), bodyContains, slowAfterMs);
    }

    public UUID getId() { return id; }
    public String getName() { return name; }
    public String getUrl() { return url; }
    public String getMethod() { return method; }
    public int getExpectedStatus() { return expectedStatus; }
    public int getIntervalSeconds() { return intervalSeconds; }
    public boolean isEnabled() { return enabled; }
    public List<String> regionList() { return Arrays.asList(regions.split(",")); }
    public String getRequestHeaders() { return requestHeaders; }
    public List<String> headerNames() {
        return requestHeaderNames == null ? List.of() : Arrays.asList(requestHeaderNames.split(","));
    }
    public String getBodyContains() { return bodyContains; }
    public Integer getSlowAfterMs() { return slowAfterMs; }
}
