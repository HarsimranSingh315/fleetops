-- #153 Work ownership (founder decisions on #153, 12 Dec 2026). A load can have a named default owner, and any
-- action-required item can be assigned to a person, by its stable item ID. Who is shown as responsible: the item's
-- assignment, else the load owner, else the roles. Only active members of the same organization; assignment never
-- grants permissions. Every version is kept and audited. Synthetic data only (CR-26).

-- ---- default load owner --------------------------------------------------------------------------------------
CREATE TABLE fleetops.load_owner (
    organization_id uuid NOT NULL,
    load_id uuid NOT NULL,
    owner_membership uuid,                        -- null after the owner was cleared
    reason text CHECK (length(btrim(reason)) BETWEEN 1 AND 300),
    changed_by uuid NOT NULL,
    changed_at timestamptz NOT NULL DEFAULT now(),
    version integer NOT NULL DEFAULT 1,
    PRIMARY KEY (organization_id, load_id),
    FOREIGN KEY (organization_id, load_id) REFERENCES fleetops.freight_load (organization_id, id),
    FOREIGN KEY (organization_id, owner_membership) REFERENCES fleetops.membership (organization_id, id),
    FOREIGN KEY (organization_id, changed_by) REFERENCES fleetops.membership (organization_id, id)
);

CREATE TABLE fleetops.load_owner_event (
    organization_id uuid NOT NULL,
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    load_id uuid NOT NULL,
    version integer NOT NULL,
    owner_membership uuid,
    reason text,
    changed_by uuid NOT NULL,
    changed_at timestamptz NOT NULL,
    PRIMARY KEY (organization_id, id),
    UNIQUE (organization_id, load_id, version),
    FOREIGN KEY (organization_id, load_id) REFERENCES fleetops.load_owner (organization_id, load_id)
);

-- ---- per-item assignment ----------------------------------------------------------------------------------------
-- item_key is the action-required item ID, e.g. 'POD_MISSING:<load>' or 'BILLING_HOLD:<problem>'. It stays the same
-- while the blocker exists and when it comes back, so a returning blocker keeps its assignment (founder decision).
CREATE TABLE fleetops.work_assignment (
    organization_id uuid NOT NULL,
    item_key text NOT NULL CHECK (item_key ~ '^[A-Z_]{3,40}:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}(:[a-z_]{2,40})?$'),
    load_id uuid NOT NULL,
    assignee_membership uuid,                     -- null when unassigned or given back
    change text NOT NULL CHECK (change IN ('assigned', 'reassigned', 'unassigned', 'claimed', 'released')),
    reason text CHECK (length(btrim(reason)) BETWEEN 1 AND 300),
    changed_by uuid NOT NULL,
    changed_at timestamptz NOT NULL DEFAULT now(),
    version integer NOT NULL DEFAULT 1,
    PRIMARY KEY (organization_id, item_key),
    FOREIGN KEY (organization_id, load_id) REFERENCES fleetops.freight_load (organization_id, id),
    FOREIGN KEY (organization_id, assignee_membership) REFERENCES fleetops.membership (organization_id, id),
    FOREIGN KEY (organization_id, changed_by) REFERENCES fleetops.membership (organization_id, id),
    CHECK ((change IN ('unassigned', 'released')) = (assignee_membership IS NULL))
);
CREATE INDEX work_assignment_load_idx ON fleetops.work_assignment (organization_id, load_id);
CREATE INDEX work_assignment_assignee_idx ON fleetops.work_assignment (organization_id, assignee_membership)
    WHERE assignee_membership IS NOT NULL;

CREATE TABLE fleetops.work_assignment_event (
    organization_id uuid NOT NULL,
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    item_key text NOT NULL,
    version integer NOT NULL,
    assignee_membership uuid,
    change text NOT NULL,
    reason text,
    changed_by uuid NOT NULL,
    changed_at timestamptz NOT NULL,
    PRIMARY KEY (organization_id, id),
    UNIQUE (organization_id, item_key, version),
    FOREIGN KEY (organization_id, item_key) REFERENCES fleetops.work_assignment (organization_id, item_key)
);

-- ---- isolation and grants ----------------------------------------------------------------------------------------
ALTER TABLE fleetops.load_owner ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.load_owner FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.load_owner
    USING (organization_id = fleetops.current_org_id()) WITH CHECK (organization_id = fleetops.current_org_id());
ALTER TABLE fleetops.load_owner_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.load_owner_event FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.load_owner_event
    USING (organization_id = fleetops.current_org_id()) WITH CHECK (organization_id = fleetops.current_org_id());
ALTER TABLE fleetops.work_assignment ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.work_assignment FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.work_assignment
    USING (organization_id = fleetops.current_org_id()) WITH CHECK (organization_id = fleetops.current_org_id());
ALTER TABLE fleetops.work_assignment_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.work_assignment_event FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.work_assignment_event
    USING (organization_id = fleetops.current_org_id()) WITH CHECK (organization_id = fleetops.current_org_id());

REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON fleetops.load_owner, fleetops.load_owner_event,
    fleetops.work_assignment, fleetops.work_assignment_event FROM fleetops_app;
GRANT SELECT ON fleetops.load_owner, fleetops.load_owner_event, fleetops.work_assignment, fleetops.work_assignment_event
    TO fleetops_app;
GRANT INSERT (organization_id, load_id, owner_membership, reason, changed_by) ON fleetops.load_owner TO fleetops_app;
GRANT UPDATE (owner_membership, reason, changed_by, version) ON fleetops.load_owner TO fleetops_app;
GRANT INSERT (organization_id, item_key, load_id, assignee_membership, change, reason, changed_by)
    ON fleetops.work_assignment TO fleetops_app;
GRANT UPDATE (assignee_membership, change, reason, changed_by, version) ON fleetops.work_assignment TO fleetops_app;

CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.load_owner
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.load_owner_event
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.work_assignment
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.work_assignment_event
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();

-- ---- versions, active members, times --------------------------------------------------------------------------
-- Keys never change; version 1 on insert, +1 on each update; a named person must be an active member at that moment.
CREATE FUNCTION fleetops.check_work_ownership() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    -- One function for both tables: fields are read by name from the row so each table's own columns are used.
    v_new jsonb := to_jsonb(NEW);
    v_person uuid := coalesce(v_new->>'owner_membership', v_new->>'assignee_membership')::uuid;
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.version <> 1 THEN
            RAISE EXCEPTION 'expected version 1' USING ERRCODE = 'FO409';
        END IF;
    ELSE
        IF NEW.version <> OLD.version + 1 OR NEW.organization_id <> OLD.organization_id OR NEW.load_id <> OLD.load_id
            OR (v_new->>'item_key') IS DISTINCT FROM (to_jsonb(OLD)->>'item_key') THEN
            RAISE EXCEPTION 'invalid ownership identity or version' USING ERRCODE = 'FO409';
        END IF;
    END IF;
    IF v_person IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM fleetops.membership m
        WHERE m.organization_id = NEW.organization_id AND m.id = v_person AND m.status = 'active') THEN
        RAISE EXCEPTION 'only an active member of this organization can be named' USING ERRCODE = 'FO409';
    END IF;
    NEW.changed_at := clock_timestamp();
    RETURN NEW;
END
$$;
REVOKE ALL ON FUNCTION fleetops.check_work_ownership() FROM PUBLIC, fleetops_app, fleetops_readonly;
CREATE TRIGGER ab_check_work_ownership BEFORE INSERT OR UPDATE ON fleetops.load_owner
    FOR EACH ROW EXECUTE FUNCTION fleetops.check_work_ownership();
CREATE TRIGGER ab_check_work_ownership BEFORE INSERT OR UPDATE ON fleetops.work_assignment
    FOR EACH ROW EXECUTE FUNCTION fleetops.check_work_ownership();
-- No deletes: history stays complete (an unassignment is a new version with no person).
CREATE FUNCTION fleetops.refuse_work_ownership_delete() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    RAISE EXCEPTION 'ownership history is never deleted' USING ERRCODE = 'FO409';
END
$$;
REVOKE ALL ON FUNCTION fleetops.refuse_work_ownership_delete() FROM PUBLIC, fleetops_app, fleetops_readonly;
CREATE TRIGGER ac_refuse_delete BEFORE DELETE ON fleetops.load_owner
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_work_ownership_delete();
CREATE TRIGGER ac_refuse_delete BEFORE DELETE ON fleetops.work_assignment
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_work_ownership_delete();

-- ---- history and audit -------------------------------------------------------------------------------------------
ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_action_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_action_check CHECK (action IN (
    'invitation.created', 'invitation.revoked', 'invitation.accepted',
    'membership.roles_changed', 'membership.removed', 'membership.left',
    'organization.provisioned', 'organization.status_changed',
    'session.signed_in', 'session.signed_out', 'session.signed_out_everywhere', 'session.token_revocation_result',
    'order.created', 'assignment.created', 'load.status_changed', 'stop_event.recorded',
    'document.uploaded', 'document.blocked',
    'customer.created', 'customer.updated', 'order.customer_set', 'order.terms_set',
    'charge.changed', 'billing.self_approval_enabled', 'billing.self_approval_disabled', 'billing.self_approval_suspended',
    'problem.changed', 'work.load_owner_changed', 'work.assignment_changed', 'request.refused'));

ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_target_type_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_target_type_check
    CHECK (target_type IN ('invitation', 'membership', 'organization', 'freight_order', 'load_assignment',
                           'freight_load', 'stop_event', 'document', 'customer', 'charge', 'load_problem', 'work_assignment'));

-- The audit target of an assignment is its load (target_id is a uuid); the code says what changed.
CREATE FUNCTION fleetops.record_work_ownership_event() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    actor uuid := nullif(current_setting('app.user_id', true), '')::uuid;
BEGIN
    IF TG_TABLE_NAME = 'load_owner' THEN
        INSERT INTO fleetops.load_owner_event (organization_id, load_id, version, owner_membership, reason, changed_by, changed_at)
        VALUES (NEW.organization_id, NEW.load_id, NEW.version, NEW.owner_membership, NEW.reason, NEW.changed_by, NEW.changed_at);
        PERFORM fleetops.write_audit_event(NEW.organization_id, CASE WHEN actor IS NULL THEN 'system' ELSE 'person' END, actor,
            'work.load_owner_changed', 'succeeded', 'freight_load', NEW.load_id,
            jsonb_build_object('code', CASE WHEN NEW.owner_membership IS NULL THEN 'cleared' ELSE 'set' END));
    ELSE
        INSERT INTO fleetops.work_assignment_event (organization_id, item_key, version, assignee_membership, change, reason,
                                                    changed_by, changed_at)
        VALUES (NEW.organization_id, NEW.item_key, NEW.version, NEW.assignee_membership, NEW.change, NEW.reason, NEW.changed_by,
                NEW.changed_at);
        PERFORM fleetops.write_audit_event(NEW.organization_id, CASE WHEN actor IS NULL THEN 'system' ELSE 'person' END, actor,
            'work.assignment_changed', 'succeeded', 'work_assignment', NEW.load_id, jsonb_build_object('code', NEW.change));
    END IF;
    RETURN NULL;
END
$$;
REVOKE ALL ON FUNCTION fleetops.record_work_ownership_event() FROM PUBLIC, fleetops_app, fleetops_readonly;
CREATE TRIGGER zz_record_work_ownership_event AFTER INSERT OR UPDATE ON fleetops.load_owner
    FOR EACH ROW EXECUTE FUNCTION fleetops.record_work_ownership_event();
CREATE TRIGGER zz_record_work_ownership_event AFTER INSERT OR UPDATE ON fleetops.work_assignment
    FOR EACH ROW EXECUTE FUNCTION fleetops.record_work_ownership_event();
