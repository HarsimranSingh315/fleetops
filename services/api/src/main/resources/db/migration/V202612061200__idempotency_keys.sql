-- FND-11 (#15), CR-14, ADR-0007: one idempotency mechanism for every critical command.
--
-- A key belongs to (organization, person, operation). It is claimed in the SAME transaction as the
-- business change and stores the response, so:
--   * a committed command replays its stored response and never runs again;
--   * a rolled-back command leaves no key, so a retry runs normally;
--   * a second request with the same key waits on the first (the unique index), then replays it; the
--     API stops waiting after 5 s and answers 409 REQUEST_IN_PROGRESS.
-- Keys expire after 7 days. Claiming a key replaces an expired row in the same statement, so an
-- expired key works again even if the purge never ran (founder review on #15). The operator purge only
-- frees space until a scheduled job exists (ADR-011).

CREATE TABLE fleetops.idempotency_key (
    id               uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id  uuid        NOT NULL REFERENCES fleetops.organization (id),
    user_id          uuid        NOT NULL REFERENCES fleetops.user_account (id),
    operation        text        NOT NULL CHECK (operation ~ '^[a-z]+(\.[a-z_]+)+$' AND length(operation) <= 80),
    idempotency_key  uuid        NOT NULL,
    -- SHA-256 (hex) of the canonical request body and path parameters.
    fingerprint      text        NOT NULL CHECK (fingerprint ~ '^[0-9a-f]{64}$'),
    -- Exactly as sent the first time (text, not jsonb, so a replay is byte-for-byte the same).
    response_status  integer     CHECK (response_status BETWEEN 200 AND 299),
    response_body    text,
    created_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT idempotency_key_unique UNIQUE (organization_id, user_id, operation, idempotency_key),
    CONSTRAINT idempotency_key_org_id_unique UNIQUE (organization_id, id)
);

CREATE INDEX idempotency_key_created_idx ON fleetops.idempotency_key (created_at);

ALTER TABLE fleetops.idempotency_key ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.idempotency_key FORCE ROW LEVEL SECURITY;

-- A person sees and claims only their own keys in the selected organization.
CREATE POLICY own_keys_in_tenant ON fleetops.idempotency_key
    USING (organization_id = fleetops.current_org_id() AND user_id = fleetops.current_user_id())
    WITH CHECK (organization_id = fleetops.current_org_id() AND user_id = fleetops.current_user_id());

-- The operator purge (below) sees and deletes expired keys of every organization, and only that (a
-- DELETE with a WHERE clause also needs the rows to be readable). It can never add or change a row.
CREATE POLICY purge_by_operator_function ON fleetops.idempotency_key TO fleetops_owner
    USING (current_setting('app.idempotency_purge', true) = 'on' AND created_at < now() - interval '7 days')
    WITH CHECK (false);

-- The owner's default privileges give the API role DELETE too: take everything back, then grant only
-- what claiming and storing need. Keys are never deleted by the API.
REVOKE ALL ON fleetops.idempotency_key FROM PUBLIC, fleetops_app, fleetops_readonly, fleetops_web;
GRANT SELECT, INSERT, UPDATE ON fleetops.idempotency_key TO fleetops_app;

-- A suspended organization is read only (FND-14): no new keys there. Deleting stays possible, so the
-- purge also clears suspended organizations' expired keys.
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE ON fleetops.idempotency_key
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();

-- Operator only (scripts/purge-idempotency-keys.sh). Returns how many expired keys were deleted.
CREATE FUNCTION fleetops.purge_idempotency_keys()
    RETURNS integer
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_deleted integer;
BEGIN
    PERFORM set_config('app.idempotency_purge', 'on', true);
    DELETE FROM fleetops.idempotency_key WHERE created_at < now() - interval '7 days';
    GET DIAGNOSTICS v_deleted = ROW_COUNT;
    PERFORM set_config('app.idempotency_purge', '', true);
    RETURN v_deleted;
END
$$;
REVOKE ALL ON FUNCTION fleetops.purge_idempotency_keys() FROM PUBLIC, fleetops_app, fleetops_readonly;
GRANT EXECUTE ON FUNCTION fleetops.purge_idempotency_keys() TO fleetops_operator;
