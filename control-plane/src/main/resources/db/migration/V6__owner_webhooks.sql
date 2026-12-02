-- Each user can register one webhook of their own for alerts about their monitors.
CREATE TABLE owner_webhooks (
    owner_id   VARCHAR(100) PRIMARY KEY,
    url        TEXT         NOT NULL,
    secret     VARCHAR(100) NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- An incident change now produces one outbox row per destination: the operator's webhook and/or the owner's.
ALTER TABLE alert_outbox ADD COLUMN destination VARCHAR(10) NOT NULL DEFAULT 'OPERATOR';  -- OPERATOR | OWNER
ALTER TABLE alert_outbox ADD COLUMN owner_id VARCHAR(100);
ALTER TABLE alert_outbox DROP CONSTRAINT uq_outbox_incident_type;
ALTER TABLE alert_outbox ADD CONSTRAINT uq_outbox_incident_type_dest UNIQUE (incident_id, type, destination);
