-- Custom request headers (encrypted, see HeaderVault), a text the response body must contain,
-- and a response time above which a check counts as down.
ALTER TABLE monitors ADD COLUMN request_headers TEXT;
ALTER TABLE monitors ADD COLUMN body_contains   VARCHAR(500);
ALTER TABLE monitors ADD COLUMN slow_after_ms   INT;
-- Header names in the clear (comma separated; a comma cannot appear in a header name), so lists and forms can
-- show which headers are set without decrypting anything.
ALTER TABLE monitors ADD COLUMN request_header_names VARCHAR(1100);
