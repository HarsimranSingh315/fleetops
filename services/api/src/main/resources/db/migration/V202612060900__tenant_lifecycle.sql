-- FND-14 (#18): tenant lifecycle. PLT-05 (K-10); founder decisions on #18 (5 Dec 2026):
--   * only the platform operator suspends, reactivates or closes an organization (this function, run
--     through scripts/organization-status.sh); closed is final here;
--   * a suspended organization is sign-in and read only: every write is refused, leaving included;
--   * a closed organization is unreachable (404 everywhere, CR-28) and refuses writes too.
-- Status changes are serialized with the organization's running transactions: every request of a member
-- holds the organization row FOR SHARE (TenantAwareTransactionManager), and a status change takes it
-- FOR UPDATE, so it waits for them, and every later transaction sees the new status.

-- Secure operational record of status changes until the audit log exists (FND-16). Like
-- provisioning_record: nobody but the database administrator reads it; only the function writes it.
CREATE TABLE fleetops.organization_status_change (
    id               uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id  uuid        NOT NULL REFERENCES fleetops.organization (id),
    from_status      text        NOT NULL,
    to_status        text        NOT NULL CHECK (to_status IN ('active', 'suspended', 'closed')),
    reason           text        NOT NULL CHECK (length(btrim(reason)) BETWEEN 3 AND 500),
    operator         text        NOT NULL DEFAULT session_user,
    changed_at       timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE fleetops.organization_status_change ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.organization_status_change FORCE ROW LEVEL SECURITY;
CREATE POLICY written_by_status_function_only ON fleetops.organization_status_change FOR INSERT
    WITH CHECK (current_setting('app.status_change', true) = 'on');
REVOKE ALL ON fleetops.organization_status_change FROM fleetops_app, fleetops_readonly;

-- Returns the previous status. Refuses unknown statuses, a missing reason, an unknown organization,
-- changing a closed organization, and a change to the same status.
CREATE FUNCTION fleetops.set_organization_status(p_organization uuid, p_status text, p_reason text)
    RETURNS text
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_previous text;
BEGIN
    IF p_organization IS NULL THEN
        RAISE EXCEPTION 'unknown organization' USING ERRCODE = 'no_data_found';
    END IF;
    IF p_status IS NULL OR p_status NOT IN ('active', 'suspended', 'closed') THEN
        RAISE EXCEPTION 'status must be active, suspended or closed' USING ERRCODE = 'check_violation';
    END IF;
    IF p_reason IS NULL OR length(btrim(p_reason)) < 3 THEN
        RAISE EXCEPTION 'a reason is required' USING ERRCODE = 'check_violation';
    END IF;
    PERFORM set_config('app.org_id', p_organization::text, true);
    -- Waits for the organization's running transactions (they hold the row FOR SHARE).
    SELECT status INTO v_previous FROM fleetops.organization WHERE id = p_organization FOR UPDATE;
    IF v_previous IS NULL THEN
        RAISE EXCEPTION 'unknown organization' USING ERRCODE = 'no_data_found';
    END IF;
    IF v_previous = 'closed' THEN
        RAISE EXCEPTION 'a closed organization stays closed' USING ERRCODE = 'check_violation';
    END IF;
    IF v_previous = p_status THEN
        RAISE EXCEPTION 'the organization is already %', p_status USING ERRCODE = 'check_violation';
    END IF;
    UPDATE fleetops.organization SET status = p_status, updated_at = now(), version = version + 1
        WHERE id = p_organization;
    PERFORM set_config('app.status_change', 'on', true);
    INSERT INTO fleetops.organization_status_change (organization_id, from_status, to_status, reason)
        VALUES (p_organization, v_previous, p_status, btrim(p_reason));
    PERFORM set_config('app.status_change', '', true);
    RETURN v_previous;
END
$$;

REVOKE ALL ON FUNCTION fleetops.set_organization_status(uuid, text, text) FROM PUBLIC, fleetops_app, fleetops_readonly;
GRANT EXECUTE ON FUNCTION fleetops.set_organization_status(uuid, text, text) TO fleetops_operator;
GRANT USAGE ON SCHEMA fleetops TO fleetops_operator;

-- ---------------------------------------------------------------------------------------------
-- Read only means read only, also below the API (defence in depth). Every tenant-owned table gets this
-- trigger; OrganizationLifecycleDatabaseTest fails the build if one doesn't (the two operational
-- records, written only by operator functions, are the listed exceptions). SQLSTATE FO423 (suspended):
-- the API answers 403 organization-suspended. SQLSTATE FO410 (closed): normally unreachable, because a
-- closed organization's members get 404 before any write; accepting an old invitation answers
-- invitation-not-valid.
CREATE FUNCTION fleetops.refuse_writes_unless_active()
    RETURNS trigger
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_org uuid := coalesce(NEW.organization_id, OLD.organization_id);
    v_context text := current_setting('app.org_id', true);
    v_status text;
BEGIN
    -- As the table owner, under forced row-level security: look at exactly this organization, then put
    -- the caller's tenant setting back (set_config with true lasts for the whole transaction).
    PERFORM set_config('app.org_id', v_org::text, true);
    SELECT status INTO v_status FROM fleetops.organization WHERE id = v_org;
    PERFORM set_config('app.org_id', coalesce(v_context, ''), true);
    IF v_status = 'closed' THEN
        RAISE EXCEPTION 'organization is closed' USING ERRCODE = 'FO410';
    ELSIF v_status IS DISTINCT FROM 'active' AND v_status IS NOT NULL THEN
        RAISE EXCEPTION 'organization is %: it is read only', v_status USING ERRCODE = 'FO423';
    END IF;
    RETURN coalesce(NEW, OLD);
END
$$;

REVOKE ALL ON FUNCTION fleetops.refuse_writes_unless_active() FROM PUBLIC, fleetops_app, fleetops_readonly;

-- "aa_" so it fires before the other BEFORE triggers on these tables (they fire in name order).
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.membership
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.membership_role
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.invitation
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();
