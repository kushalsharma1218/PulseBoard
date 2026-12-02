CREATE TABLE alert_outbox (
    id              UUID PRIMARY KEY,
    incident_id     UUID         NOT NULL,
    monitor_id      UUID         NOT NULL,
    type            VARCHAR(30)  NOT NULL,
    payload         TEXT         NOT NULL,
    status          VARCHAR(10)  NOT NULL DEFAULT 'PENDING',   -- PENDING | SENT | FAILED (dead letter)
    attempts        INT          NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ  NOT NULL DEFAULT now(),       -- also used as the claim lease
    last_error      TEXT,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    sent_at         TIMESTAMPTZ,
    CONSTRAINT uq_outbox_incident_type UNIQUE (incident_id, type)
);
CREATE INDEX idx_outbox_due ON alert_outbox(status, next_attempt_at);
