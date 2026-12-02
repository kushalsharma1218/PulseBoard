ALTER TABLE monitors ADD COLUMN owner_id VARCHAR(100) NOT NULL DEFAULT 'legacy';
CREATE INDEX idx_monitors_owner ON monitors(owner_id);
