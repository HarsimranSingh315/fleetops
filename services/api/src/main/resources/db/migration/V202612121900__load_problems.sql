-- WF-04 A4 (#142; DSP-11, FIN-02, K-16): problems and disputes on a load, with an explicit billing impact.
-- A problem with billing_impact = 'hold' blocks invoicing until it is resolved, cancelled or its hold is released
-- with a reason (the FIN-02 override). Every version is kept as a snapshot and audited by triggers.
-- Synthetic data only (CR-26). Problem types are pending carrier validation (UX-01).
CREATE TABLE fleetops.load_problem (
    organization_id uuid NOT NULL,
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    load_id uuid NOT NULL,
    problem_type text NOT NULL CHECK (problem_type IN (
        'delay', 'breakdown', 'refused_freight', 'damaged_freight', 'shortage', 'detention', 'border_hold',
        'customer_dispute', 'rate_dispute', 'missing_document', 'other')),
    priority text NOT NULL CHECK (priority IN ('critical', 'high', 'normal')),
    billing_impact text NOT NULL CHECK (billing_impact IN ('hold', 'none')),
    responsible_membership uuid NOT NULL,
    summary text NOT NULL CHECK (length(btrim(summary)) BETWEEN 1 AND 300),
    evidence_id uuid,
    status text NOT NULL DEFAULT 'open' CHECK (status IN ('open', 'resolved', 'cancelled')),
    resolution text CHECK (length(btrim(resolution)) BETWEEN 1 AND 300),
    -- The reason for the latest change when one is needed (cancelling, releasing a hold); history keeps each one.
    reason text CHECK (length(btrim(reason)) BETWEEN 1 AND 300),
    opened_by uuid NOT NULL,
    changed_by uuid NOT NULL,
    opened_at timestamptz NOT NULL DEFAULT now(),
    changed_at timestamptz NOT NULL DEFAULT now(),
    closed_at timestamptz,
    version integer NOT NULL DEFAULT 1,
    PRIMARY KEY (organization_id, id),
    UNIQUE (organization_id, load_id, id),
    FOREIGN KEY (organization_id, load_id) REFERENCES fleetops.freight_load (organization_id, id),
    FOREIGN KEY (organization_id, load_id, evidence_id) REFERENCES fleetops.document (organization_id, load_id, id),
    FOREIGN KEY (organization_id, responsible_membership) REFERENCES fleetops.membership (organization_id, id),
    FOREIGN KEY (organization_id, opened_by) REFERENCES fleetops.membership (organization_id, id),
    FOREIGN KEY (organization_id, changed_by) REFERENCES fleetops.membership (organization_id, id),
    CHECK ((status = 'open') = (closed_at IS NULL)),
    CHECK ((status = 'resolved') = (resolution IS NOT NULL)),
    CHECK (status <> 'cancelled' OR reason IS NOT NULL)
);
CREATE INDEX load_problem_open_idx ON fleetops.load_problem (organization_id, load_id) WHERE status = 'open';

CREATE TABLE fleetops.load_problem_event (
    organization_id uuid NOT NULL,
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    problem_id uuid NOT NULL,
    version integer NOT NULL,
    changed_at timestamptz NOT NULL,
    changed_by uuid NOT NULL,
    snapshot jsonb NOT NULL,
    PRIMARY KEY (organization_id, id),
    UNIQUE (organization_id, problem_id, version),
    FOREIGN KEY (organization_id, problem_id) REFERENCES fleetops.load_problem (organization_id, id),
    FOREIGN KEY (organization_id, changed_by) REFERENCES fleetops.membership (organization_id, id)
);

ALTER TABLE fleetops.load_problem ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.load_problem FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.load_problem
    USING (organization_id = fleetops.current_org_id()) WITH CHECK (organization_id = fleetops.current_org_id());
ALTER TABLE fleetops.load_problem_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.load_problem_event FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.load_problem_event
    USING (organization_id = fleetops.current_org_id()) WITH CHECK (organization_id = fleetops.current_org_id());

-- The API reads both tables and writes only the columns its commands need; history is written by a trigger.
REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON fleetops.load_problem FROM fleetops_app;
REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON fleetops.load_problem_event FROM fleetops_app;
GRANT SELECT ON fleetops.load_problem, fleetops.load_problem_event TO fleetops_app;
GRANT INSERT (organization_id, load_id, problem_type, priority, billing_impact, responsible_membership, summary,
              evidence_id, opened_by, changed_by)
    ON fleetops.load_problem TO fleetops_app;
GRANT UPDATE (priority, billing_impact, responsible_membership, summary, evidence_id, status, resolution, reason,
              changed_by, version)
    ON fleetops.load_problem TO fleetops_app;

CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.load_problem
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.load_problem_event
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();

-- State machine (CR-15): open -> open (edits), resolved or cancelled. Closed problems never change.
-- Releasing a hold (hold -> none while open) needs a reason; times are set here, never by the caller.
CREATE FUNCTION fleetops.check_load_problem() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.version <> 1 OR NEW.status <> 'open' OR NEW.opened_by <> NEW.changed_by
            OR NEW.resolution IS NOT NULL OR NEW.reason IS NOT NULL THEN
            RAISE EXCEPTION 'expected a new open problem' USING ERRCODE = 'FO409';
        END IF;
        NEW.opened_at := clock_timestamp();
        NEW.closed_at := NULL;
    ELSE
        IF NEW.version <> OLD.version + 1 OR
            (NEW.organization_id, NEW.id, NEW.load_id, NEW.problem_type, NEW.opened_by, NEW.opened_at)
            IS DISTINCT FROM
            (OLD.organization_id, OLD.id, OLD.load_id, OLD.problem_type, OLD.opened_by, OLD.opened_at) THEN
            RAISE EXCEPTION 'invalid problem identity or version' USING ERRCODE = 'FO409';
        END IF;
        IF OLD.status <> 'open' THEN
            RAISE EXCEPTION 'a closed problem cannot change' USING ERRCODE = 'FO409';
        END IF;
        IF NEW.status <> 'open' AND
            (NEW.priority, NEW.billing_impact, NEW.responsible_membership, NEW.summary, NEW.evidence_id)
            IS DISTINCT FROM
            (OLD.priority, OLD.billing_impact, OLD.responsible_membership, OLD.summary, OLD.evidence_id) THEN
            RAISE EXCEPTION 'edit before closing a problem' USING ERRCODE = 'FO409';
        END IF;
        IF OLD.billing_impact = 'hold' AND NEW.billing_impact = 'none' THEN
            IF NEW.reason IS NULL THEN
                RAISE EXCEPTION 'releasing a billing hold needs a reason' USING ERRCODE = 'FO409';
            END IF;
        ELSIF NEW.status <> 'cancelled' THEN
            -- A reason belongs to the change that needed it, so it is never carried into a later version.
            NEW.reason := NULL;
        END IF;
        NEW.closed_at := CASE WHEN NEW.status = 'open' THEN NULL ELSE clock_timestamp() END;
    END IF;
    NEW.changed_at := clock_timestamp();
    RETURN NEW;
END
$$;
REVOKE ALL ON FUNCTION fleetops.check_load_problem() FROM PUBLIC, fleetops_app, fleetops_readonly;
CREATE TRIGGER ab_check_load_problem BEFORE INSERT OR UPDATE ON fleetops.load_problem
    FOR EACH ROW EXECUTE FUNCTION fleetops.check_load_problem();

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
    'problem.changed', 'request.refused'));

ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_target_type_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_target_type_check
    CHECK (target_type IN ('invitation', 'membership', 'organization', 'freight_order', 'load_assignment',
                           'freight_load', 'stop_event', 'document', 'customer', 'charge', 'load_problem'));

-- History and audit: code is the new status, or hold_released / hold_set when only the billing impact changed.
CREATE FUNCTION fleetops.record_load_problem_event() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    actor uuid := nullif(current_setting('app.user_id', true), '')::uuid;
    v_code text := NEW.status;
BEGIN
    IF TG_OP = 'UPDATE' AND NEW.status = 'open' AND OLD.billing_impact <> NEW.billing_impact THEN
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
CREATE TRIGGER zz_record_load_problem_event AFTER INSERT OR UPDATE ON fleetops.load_problem
    FOR EACH ROW EXECUTE FUNCTION fleetops.record_load_problem_event();
