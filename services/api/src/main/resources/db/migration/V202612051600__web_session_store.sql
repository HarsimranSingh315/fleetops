-- ID-2 (#65): the website's server-side session store (founder decision 4 Dec 2026; ADR-0018).
-- Only fleetops_web can use this table, and fleetops_web can use nothing else.
--
-- * id_hash: SHA-256 of the random session ID; the ID itself lives only in the browser cookie
--   (inside the SDK's encrypted cookie), so a database leak can't be replayed as a cookie.
-- * data: the session (including access and refresh tokens) encrypted by the website with
--   AES-256-GCM; the key is in the website's environment, never in the database.
-- * user_sub, issuer, sid: plain, so "sign out everywhere" and logout tokens can find sessions.
-- * privileged: set when the person holds owner, admin, accounting or manager anywhere; the stricter
--   session limits then apply (identity plan 10.1).

CREATE TABLE web_session.session (
    id_hash     text        PRIMARY KEY CHECK (id_hash ~ '^[0-9a-f]{64}$'),
    issuer      text        NOT NULL CHECK (length(issuer) BETWEEN 1 AND 500),
    user_sub    text        NOT NULL CHECK (length(user_sub) BETWEEN 1 AND 500),
    sid         text        CHECK (length(sid) <= 500),
    privileged  boolean     NOT NULL DEFAULT false,
    data        bytea       NOT NULL,
    created_at  timestamptz NOT NULL,
    updated_at  timestamptz NOT NULL,
    expires_at  timestamptz NOT NULL
);

CREATE INDEX session_user_idx ON web_session.session (issuer, user_sub);
CREATE INDEX session_sid_idx ON web_session.session (sid);
CREATE INDEX session_expires_idx ON web_session.session (expires_at);

GRANT SELECT, INSERT, UPDATE, DELETE ON web_session.session TO fleetops_web;
