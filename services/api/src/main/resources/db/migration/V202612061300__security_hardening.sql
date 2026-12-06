-- FND-17 (#21): SEC-13 sign-in abuse limits and SEC-14 reserved organization slugs.
-- Scope and founder clarifications on #21 (5 Dec 2026).

-- SEC-14: names FleetOps uses or may use for itself can't be an organization's slug (SRS: api, www,
-- app, mail, admin; plus the founder-approved additions).
ALTER TABLE fleetops.organization ADD CONSTRAINT organization_slug_not_reserved CHECK (slug NOT IN (
    'api', 'www', 'app', 'mail', 'admin',
    'auth', 'login', 'status', 'support', 'help', 'docs', 'security', 'billing', 'fleetops'));

-- SEC-13: the website's rate-limit counters (per IP address and per invitation). The website is the
-- only role that can use them, like its sessions.
--   * key_hash is an HMAC of the address (or invitation) with a key only the website knows: an IP
--     address is never stored in clear;
--   * a row lives for one window. Every rate-limit check first deletes the rows whose window has
--     ended, in the same transaction, so an address hash is gone at the next check by anyone after
--     its window (and at the website's periodic cleanup).
CREATE TABLE web_session.rate_limit (
    bucket      text        NOT NULL CHECK (bucket ~ '^[a-z][a-z-]{1,39}$'),
    key_hash    text        NOT NULL CHECK (key_hash ~ '^[0-9a-f]{64}$'),
    hits        integer     NOT NULL CHECK (hits >= 1),
    expires_at  timestamptz NOT NULL,
    PRIMARY KEY (bucket, key_hash)
);

CREATE INDEX rate_limit_expires_idx ON web_session.rate_limit (expires_at);

REVOKE ALL ON web_session.rate_limit FROM PUBLIC;
GRANT SELECT, INSERT, UPDATE, DELETE ON web_session.rate_limit TO fleetops_web;
