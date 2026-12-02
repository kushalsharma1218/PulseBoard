CREATE TABLE incidents (
    id          UUID PRIMARY KEY,
    monitor_id  UUID        NOT NULL,
    status      VARCHAR(10) NOT NULL,
    opened_at   TIMESTAMPTZ NOT NULL,
    resolved_at TIMESTAMPTZ
);
CREATE INDEX idx_incidents_monitor_opened ON incidents(monitor_id, opened_at DESC);
