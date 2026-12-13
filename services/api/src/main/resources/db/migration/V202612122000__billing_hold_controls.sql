-- WF-04 A4.1 (#145; FIN-02, K-16; founder decisions on #142, 12 Dec 2026). Operational resolution and financial
-- release are separate:
--   * resolving or cancelling a problem that holds billing does not end the hold;
--   * only an owner or a manager releases a hold, with a reason, also after the problem is closed;
--   * the person who set the hold cannot release it.
-- Enforced here as well as in the API. Synthetic data only (CR-26).

-- Who set the current hold. Written only by the trigger below (the API has no grant on it).
ALTER TABLE fleetops.load_problem ADD COLUMN hold_set_by uuid;
ALTER TABLE fleetops.load_problem ADD CONSTRAINT load_problem_hold_set_by_fkey
    FOREIGN KEY (organization_id, hold_set_by) REFERENCES fleetops.membership (organization_id, id);
-- Rows written before this migration (synthetic only): the hold was set when the problem was opened.
ALTER TABLE fleetops.load_problem DISABLE TRIGGER USER;
UPDATE fleetops.load_problem SET hold_set_by = opened_by WHERE billing_impact = 'hold';
ALTER TABLE fleetops.load_problem ENABLE TRIGGER USER;
ALTER TABLE fleetops.load_problem ADD CONSTRAINT load_problem_hold_set_by_check
    CHECK ((billing_impact = 'hold') = (hold_set_by IS NOT NULL));

-- The roles that may release a billing hold; must match billing.hold_release in RolePermissions (tested).
CREATE FUNCTION fleetops.billing_hold_release_roles() RETURNS text[]
LANGUAGE sql IMMUTABLE SET search_path = pg_catalog, pg_temp AS $$ SELECT ARRAY['manager', 'owner']::text[] $$;

CREATE OR REPLACE FUNCTION fleetops.check_load_problem() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    releasing boolean;
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.version <> 1 OR NEW.status <> 'open' OR NEW.opened_by <> NEW.changed_by
            OR NEW.resolution IS NOT NULL OR NEW.reason IS NOT NULL THEN
            RAISE EXCEPTION 'expected a new open problem' USING ERRCODE = 'FO409';
        END IF;
        NEW.opened_at := clock_timestamp();
        NEW.closed_at := NULL;
        NEW.hold_set_by := CASE WHEN NEW.billing_impact = 'hold' THEN NEW.opened_by END;
    ELSE
        IF NEW.version <> OLD.version + 1 OR
            (NEW.organization_id, NEW.id, NEW.load_id, NEW.problem_type, NEW.opened_by, NEW.opened_at)
            IS DISTINCT FROM
            (OLD.organization_id, OLD.id, OLD.load_id, OLD.problem_type, OLD.opened_by, OLD.opened_at) THEN
            RAISE EXCEPTION 'invalid problem identity or version' USING ERRCODE = 'FO409';
        END IF;
        releasing := OLD.billing_impact = 'hold' AND NEW.billing_impact = 'none';
        IF OLD.status <> 'open' THEN
            -- A closed problem never changes, except that its billing hold can still be released.
            IF NOT releasing OR (NEW.status, NEW.priority, NEW.responsible_membership, NEW.summary, NEW.evidence_id, NEW.resolution)
                IS DISTINCT FROM (OLD.status, OLD.priority, OLD.responsible_membership, OLD.summary, OLD.evidence_id, OLD.resolution) THEN
                RAISE EXCEPTION 'a closed problem cannot change' USING ERRCODE = 'FO409';
            END IF;
        ELSIF NEW.status <> 'open' AND
            (NEW.priority, NEW.billing_impact, NEW.responsible_membership, NEW.summary, NEW.evidence_id)
            IS DISTINCT FROM
            (OLD.priority, OLD.billing_impact, OLD.responsible_membership, OLD.summary, OLD.evidence_id) THEN
            -- Resolving or cancelling never changes the billing impact: a hold outlives the problem until released.
            RAISE EXCEPTION 'edit before closing a problem' USING ERRCODE = 'FO409';
        END IF;
        IF releasing THEN
            IF NEW.reason IS NULL THEN
                RAISE EXCEPTION 'releasing a billing hold needs a reason' USING ERRCODE = 'FO409';
            END IF;
            IF NEW.changed_by = OLD.hold_set_by THEN
                RAISE EXCEPTION 'the person who set a billing hold cannot release it' USING ERRCODE = 'FO409';
            END IF;
            IF NOT EXISTS (
                SELECT 1 FROM fleetops.membership m
                JOIN fleetops.membership_role r ON r.organization_id = m.organization_id AND r.membership_id = m.id
                WHERE m.organization_id = NEW.organization_id AND m.id = NEW.changed_by AND m.status = 'active'
                  AND r.role = ANY (fleetops.billing_hold_release_roles())
            ) THEN
                RAISE EXCEPTION 'only an owner or a manager releases a billing hold' USING ERRCODE = 'FO409';
            END IF;
            NEW.hold_set_by := NULL;
        ELSIF OLD.billing_impact = 'none' AND NEW.billing_impact = 'hold' THEN
            NEW.hold_set_by := NEW.changed_by;
            NEW.reason := NULL;
        ELSE
            NEW.hold_set_by := OLD.hold_set_by;
            IF NEW.status <> 'cancelled' THEN
                -- A reason belongs to the change that needed it, so it is never carried into a later version.
                NEW.reason := NULL;
            END IF;
        END IF;
        NEW.closed_at := CASE WHEN OLD.status <> 'open' THEN OLD.closed_at
                              WHEN NEW.status = 'open' THEN NULL ELSE clock_timestamp() END;
    END IF;
    NEW.changed_at := clock_timestamp();
    RETURN NEW;
END
$$;
REVOKE ALL ON FUNCTION fleetops.check_load_problem() FROM PUBLIC, fleetops_app, fleetops_readonly;

-- Audit: hold_released / hold_set whenever the billing impact changes (also on a closed problem); else the status.
CREATE OR REPLACE FUNCTION fleetops.record_load_problem_event() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    actor uuid := nullif(current_setting('app.user_id', true), '')::uuid;
    v_code text := NEW.status;
BEGIN
    IF TG_OP = 'UPDATE' AND OLD.billing_impact <> NEW.billing_impact THEN
        v_code := CASE WHEN NEW.billing_impact = 'none' THEN 'hold_released' ELSE 'hold_set' END;
    END IF;
    INSERT INTO fleetops.load_problem_event (organization_id, problem_id, version, changed_at, changed_by, snapshot)
    VALUES (NEW.organization_id, NEW.id, NEW.version, NEW.changed_at, NEW.changed_by, to_jsonb(NEW));
    PERFORM fleetops.write_audit_event(NEW.organization_id,
        CASE WHEN actor IS NULL THEN 'system' ELSE 'person' END, actor,
        'problem.changed', 'succeeded', 'load_problem', NEW.id, jsonb_build_object('code', v_code));
    RETURN NULL;
END
$$;
REVOKE ALL ON FUNCTION fleetops.record_load_problem_event() FROM PUBLIC, fleetops_app, fleetops_readonly;
