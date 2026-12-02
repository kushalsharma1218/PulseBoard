CREATE TABLE status_pages (
    id         UUID PRIMARY KEY,
    slug       VARCHAR(63)  NOT NULL UNIQUE,
    title      VARCHAR(100) NOT NULL,
    owner_id   VARCHAR(100) NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_status_pages_owner ON status_pages(owner_id);

CREATE TABLE status_page_monitors (
    page_id    UUID NOT NULL REFERENCES status_pages(id) ON DELETE CASCADE,
    monitor_id UUID NOT NULL REFERENCES monitors(id)     ON DELETE CASCADE,
    position   INT  NOT NULL DEFAULT 0,
    PRIMARY KEY (page_id, monitor_id)
);
CREATE INDEX idx_spm_monitor ON status_page_monitors(monitor_id);
