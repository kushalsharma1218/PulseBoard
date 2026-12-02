CREATE TABLE monitors (
    id               UUID PRIMARY KEY,
    name             VARCHAR(200) NOT NULL,
    url              VARCHAR(2048) NOT NULL,
    method           VARCHAR(10)  NOT NULL DEFAULT 'GET',
    expected_status  INT          NOT NULL DEFAULT 200,
    interval_seconds INT          NOT NULL DEFAULT 30,
    regions          VARCHAR(500) NOT NULL DEFAULT 'us-east',
    enabled          BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now()
);
