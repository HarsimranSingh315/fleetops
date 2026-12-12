-- WF-04 A3a follow-up (#122; ADR-0023 §6, founder decisions on #121, 12 Dec 2026): the sole-approver exception.
--
-- * Off by default. Only an owner turns it on, with a reason, and only while exactly one active member holds a role
--   that may approve charges. Turning it on, turning it off, its automatic suspension and every use are audited.
-- * Any change to who may approve (an approver role added or removed, or a membership's status changing) suspends an
--   enabled exception in the same transaction as the change; it stays off until an owner turns it on again.
-- * A self-approval needs the flag and a reason; the charge trigger re-checks the policy under a row lock, so a
--   concurrent membership change and a self-approval can't interleave (one waits for the other).
-- Synthetic data only (CR-26).

-- Roles that may approve charges. Must match RolePermissions (charges.approve); a test checks they agree.
CREATE FUNCTION fleetops.charge_approver_roles()
    RETURNS text[]
    LANGUAGE sql
    IMMUTABLE
    SET search_path = pg_catalog, pg_temp
    AS $$ SELECT ARRAY['accounting', 'owner']::text[] $$;
REVOKE ALL ON FUNCTION fleetops.charge_approver_roles() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION fleetops.charge_approver_roles() TO fleetops_app;

ALTER TABLE fleetops.charge
    ADD COLUMN self_approved boolean NOT NULL DEFAULT false,
    ADD COLUMN self_approval_reason text CHECK (self_approval_reason IS NULL OR (length(btrim(self_approval_reason)) BETWEEN 1 AND 200
                                                                                AND self_approval_reason !~ '[[:cntrl:]]')),
    ADD CONSTRAINT charge_self_approval_shape CHECK (self_approved = (self_approval_reason IS NOT NULL));
GRANT UPDATE (self_approved, self_approval_reason) ON fleetops.charge TO fleetops_app;

CREATE TABLE fleetops.billing_policy (
    organization_id           uuid        NOT NULL,
    self_approval_enabled     boolean     NOT NULL DEFAULT false,
    -- The only member who could approve when the exception was turned on; it applies only while that stays true.
    sole_approver_membership  uuid,
    changed_by_membership     uuid,
    change_reason             text        CHECK (change_reason IS NULL OR (length(btrim(change_reason)) BETWEEN 1 AND 200
                                                                           AND change_reason !~ '[[:cntrl:]]')),
    changed_at                timestamptz NOT NULL DEFAULT now(),
    suspended_at              timestamptz,
    version                   integer     NOT NULL DEFAULT 0,
    PRIMARY KEY (organization_id),
    CONSTRAINT billing_policy_org_fk FOREIGN KEY (organization_id) REFERENCES fleetops.organization (id),
    CONSTRAINT billing_policy_sole_fk FOREIGN KEY (organization_id, sole_approver_membership)
        REFERENCES fleetops.membership (organization_id, id),
    CONSTRAINT billing_policy_changed_by_fk FOREIGN KEY (organization_id, changed_by_membership)
        REFERENCES fleetops.membership (organization_id, id),
    CONSTRAINT billing_policy_enabled_shape CHECK (NOT self_approval_enabled
                                                   OR (sole_approver_membership IS NOT NULL AND change_reason IS NOT NULL))
);
ALTER TABLE fleetops.billing_policy ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.billing_policy FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.billing_policy
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());
REVOKE DELETE, TRUNCATE ON fleetops.billing_policy FROM fleetops_app;
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.billing_policy
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();

-- ---------------------------------------------------------------------------------------------
-- Audit (SEC-08): IDs and codes only.
ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_action_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_action_check CHECK (action IN (
    'invitation.created', 'invitation.revoked', 'invitation.accepted',
    'membership.roles_changed', 'membership.removed', 'membership.left',
    'organization.provisioned', 'organization.status_changed',
    'session.signed_in', 'session.signed_out', 'session.signed_out_everywhere', 'session.token_revocation_result',
    'order.created', 'assignment.created', 'load.status_changed', 'stop_event.recorded',
    'document.uploaded', 'document.blocked',
    'customer.created', 'customer.updated', 'order.customer_set', 'order.terms_set',
    'charge.changed',
    'billing.self_approval_enabled', 'billing.self_approval_disabled', 'billing.self_approval_suspended',
    'request.refused'));

CREATE FUNCTION fleetops.audit_billing_policy()
    RETURNS trigger
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_actor uuid := nullif(current_setting('app.user_id', true), '')::uuid;
    v_action text;
BEGIN
    IF NEW.self_approval_enabled AND (TG_OP = 'INSERT' OR NOT OLD.self_approval_enabled) THEN
        v_action := 'billing.self_approval_enabled';
    ELSIF TG_OP = 'UPDATE' AND OLD.self_approval_enabled AND NOT NEW.self_approval_enabled THEN
        v_action := CASE WHEN NEW.suspended_at IS NOT NULL THEN 'billing.self_approval_suspended'
                         ELSE 'billing.self_approval_disabled' END;
    ELSE
        RETURN NULL;
    END IF;
    PERFORM fleetops.write_audit_event(NEW.organization_id,
        CASE WHEN v_actor IS NULL THEN 'system' ELSE 'person' END, v_actor,
        v_action, 'succeeded', 'organization', NEW.organization_id, '{}');
    RETURN NULL;
END
$$;
REVOKE ALL ON FUNCTION fleetops.audit_billing_policy() FROM PUBLIC, fleetops_app, fleetops_readonly;
CREATE TRIGGER zz_audit_billing_policy AFTER INSERT OR UPDATE ON fleetops.billing_policy
    FOR EACH ROW EXECUTE FUNCTION fleetops.audit_billing_policy();

-- Any change to who may approve suspends an enabled exception, in the same transaction as the change.
CREATE FUNCTION fleetops.suspend_self_approval_on_approver_change()
    RETURNS trigger
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_org uuid := coalesce(NEW.organization_id, OLD.organization_id);
    v_context text := current_setting('app.org_id', true);
BEGIN
    IF TG_TABLE_NAME = 'membership_role' THEN
        IF coalesce(NEW.role, OLD.role) <> ALL (fleetops.charge_approver_roles()) THEN
            RETURN NULL;
        END IF;
    ELSIF NEW.status = OLD.status THEN
        RETURN NULL;
    END IF;
    -- As the table owner under forced row-level security: act for exactly this organization, then restore.
    PERFORM set_config('app.org_id', v_org::text, true);
    UPDATE fleetops.billing_policy
       SET self_approval_enabled = false, suspended_at = now(), version = version + 1
     WHERE organization_id = v_org AND self_approval_enabled;
    PERFORM set_config('app.org_id', coalesce(v_context, ''), true);
    RETURN NULL;
END
$$;
REVOKE ALL ON FUNCTION fleetops.suspend_self_approval_on_approver_change() FROM PUBLIC, fleetops_app, fleetops_readonly;
CREATE TRIGGER zz_suspend_self_approval AFTER INSERT OR DELETE ON fleetops.membership_role
    FOR EACH ROW EXECUTE FUNCTION fleetops.suspend_self_approval_on_approver_change();
CREATE TRIGGER zz_suspend_self_approval AFTER UPDATE OF status ON fleetops.membership
    FOR EACH ROW EXECUTE FUNCTION fleetops.suspend_self_approval_on_approver_change();

-- ---------------------------------------------------------------------------------------------
-- The charge rules of V202612121500, with one change: an approval by the proposer or last editor is allowed only as
-- a flagged self-approval under the exception, re-checked here under a lock on the policy row.
CREATE OR REPLACE FUNCTION fleetops.check_charge_version() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    terms fleetops.order_commercial_terms%ROWTYPE;
    policy fleetops.billing_policy%ROWTYPE;
    approvers integer;
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.version <> 1 OR NEW.status <> 'proposed' OR NEW.proposed_by <> NEW.changed_by OR NEW.self_approved THEN
            RAISE EXCEPTION 'expected initial proposal' USING ERRCODE = 'FO409';
        END IF;
        IF NEW.revises_charge_id IS NOT NULL AND NOT EXISTS (
            SELECT 1 FROM fleetops.charge WHERE organization_id = NEW.organization_id AND load_id = NEW.load_id
                AND id = NEW.revises_charge_id AND status = 'rejected'
        ) THEN
            RAISE EXCEPTION 'revision requires a rejected charge' USING ERRCODE = 'FO409';
        END IF;
    ELSE
        IF NEW.version <> OLD.version + 1 OR
            (NEW.organization_id, NEW.id, NEW.load_id, NEW.order_id, NEW.proposed_by, NEW.revises_charge_id)
            IS DISTINCT FROM
            (OLD.organization_id, OLD.id, OLD.load_id, OLD.order_id, OLD.proposed_by, OLD.revises_charge_id) THEN
            RAISE EXCEPTION 'invalid charge identity or version' USING ERRCODE = 'FO409';
        END IF;
        IF NOT ((OLD.status = 'proposed' AND NEW.status IN ('proposed','approved','rejected','withdrawn'))
                OR (OLD.status = 'approved' AND NEW.status = 'voided')) THEN
            RAISE EXCEPTION 'invalid charge transition' USING ERRCODE = 'FO409';
        END IF;
        IF NEW.status <> 'proposed' AND
            (NEW.terms_version, NEW.charge_type, NEW.description, NEW.quantity, NEW.unit_amount, NEW.currency,
             NEW.taxable, NEW.stop_id, NEW.period_start, NEW.period_end, NEW.external_reference, NEW.evidence_id)
            IS DISTINCT FROM
            (OLD.terms_version, OLD.charge_type, OLD.description, OLD.quantity, OLD.unit_amount, OLD.currency,
             OLD.taxable, OLD.stop_id, OLD.period_start, OLD.period_end, OLD.external_reference, OLD.evidence_id) THEN
            RAISE EXCEPTION 'edit before deciding a charge' USING ERRCODE = 'FO409';
        END IF;
        IF NEW.status = 'withdrawn' AND NEW.changed_by <> OLD.proposed_by THEN
            RAISE EXCEPTION 'only the proposer can withdraw' USING ERRCODE = 'FO409';
        END IF;
        -- The self-approval flag is set only by the approval itself and never changes afterwards.
        IF (NEW.self_approved, NEW.self_approval_reason) IS DISTINCT FROM (OLD.self_approved, OLD.self_approval_reason)
           AND NOT (OLD.status = 'proposed' AND NEW.status = 'approved') THEN
            RAISE EXCEPTION 'self-approval flag is set only on approval' USING ERRCODE = 'FO409';
        END IF;
        IF NEW.status = 'approved' AND OLD.status = 'proposed' THEN
            IF NEW.changed_by IN (OLD.proposed_by, OLD.changed_by) THEN
                IF NOT NEW.self_approved THEN
                    RAISE EXCEPTION 'independent approval required' USING ERRCODE = 'FO409';
                END IF;
                -- Lock the policy row: a membership change that would suspend it waits for us, or we see it suspended.
                SELECT * INTO policy FROM fleetops.billing_policy WHERE organization_id = NEW.organization_id FOR UPDATE;
                SELECT count(DISTINCT m.id) INTO approvers FROM fleetops.membership m
                    JOIN fleetops.membership_role r ON r.organization_id = m.organization_id AND r.membership_id = m.id
                    WHERE m.organization_id = NEW.organization_id AND m.status = 'active'
                      AND r.role = ANY (fleetops.charge_approver_roles());
                IF policy.self_approval_enabled IS NOT TRUE OR policy.sole_approver_membership IS DISTINCT FROM NEW.changed_by
                   OR approvers <> 1 THEN
                    RAISE EXCEPTION 'self-approval is not allowed now' USING ERRCODE = 'FO409';
                END IF;
            ELSIF NEW.self_approved THEN
                RAISE EXCEPTION 'only the proposer''s own approval can be flagged' USING ERRCODE = 'FO409';
            END IF;
        END IF;
    END IF;
    IF NEW.status IN ('proposed','approved') THEN
        -- Serialize with OrderTermsService amendments on this same order.
        PERFORM 1 FROM fleetops.order_customer WHERE organization_id = NEW.organization_id
            AND order_id = NEW.order_id FOR UPDATE;
        SELECT * INTO terms FROM fleetops.order_commercial_terms WHERE organization_id = NEW.organization_id
            AND order_id = NEW.order_id ORDER BY version DESC LIMIT 1;
        IF terms.version IS DISTINCT FROM NEW.terms_version OR terms.billing_currency IS DISTINCT FROM NEW.currency THEN
            RAISE EXCEPTION 'review current order terms and currency' USING ERRCODE = 'FO409';
        END IF;
    END IF;
    NEW.changed_at := clock_timestamp();
    RETURN NEW;
END
$$;

-- History and audit as before; a flagged self-approval is audited with its own code.
CREATE OR REPLACE FUNCTION fleetops.record_charge_event() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    actor uuid := nullif(current_setting('app.user_id', true), '')::uuid;
BEGIN
    INSERT INTO fleetops.charge_event (organization_id, charge_id, version, changed_at, changed_by, snapshot)
    VALUES (NEW.organization_id, NEW.id, NEW.version, NEW.changed_at, NEW.changed_by, to_jsonb(NEW));
    PERFORM fleetops.write_audit_event(NEW.organization_id,
        CASE WHEN actor IS NULL THEN 'system' ELSE 'person' END, actor,
        'charge.changed', 'succeeded', 'charge', NEW.id,
        jsonb_build_object('code', CASE WHEN NEW.self_approved AND NEW.status = 'approved'
                                         AND (TG_OP = 'INSERT' OR OLD.status = 'proposed') THEN 'self_approved'
                                        ELSE NEW.status END));
    RETURN NULL;
END
$$;
