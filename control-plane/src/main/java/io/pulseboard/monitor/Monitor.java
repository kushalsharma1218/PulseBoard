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
    }

    public MonitorResponse toResponse() {
        return new MonitorResponse(id, name, url, method, expectedStatus, intervalSeconds,
                Arrays.asList(regions.split(",")), enabled, createdAt);
    }

    public UUID getId() { return id; }
    public String getName() { return name; }
    public String getUrl() { return url; }
    public String getMethod() { return method; }
    public int getExpectedStatus() { return expectedStatus; }
    public int getIntervalSeconds() { return intervalSeconds; }
    public boolean isEnabled() { return enabled; }
    public List<String> regionList() { return Arrays.asList(regions.split(",")); }
}
