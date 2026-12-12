-- WF-04 A3a (#122, ADR-0023 with the #121 refinements): charge lines with an exact-money, audited lifecycle.
--
-- * charge: one line on a load. quantity x unit amount is rounded half-up to the cent ONCE and stored; the
--   database checks the stored amount equals that calculation. Zero and negative amounts are refused (founder,
--   12 Dec 2026). Lifecycle: proposed -> approved | rejected; approved -> voided (with a reason, before invoicing).
--   rejected and voided are final. A revision of a rejected charge is a new charge pointing at it.
-- * charge_event: insert-only history, one row per change with a full snapshot (written by trigger).
-- * billing_policy: the sole-approver exception, off by default. Turned on only by an owner with a reason, and
--   only while exactly one member can approve charges. It is suspended automatically (and must be turned on again
--   explicitly) as soon as the set of possible approvers changes; a trigger on memberships and roles does that in
--   the same transaction as the change, so no concurrent change can slip past it.
-- Invoicing (status 'invoiced') comes with WF-04 C. Border fees wait for XB-01. Synthetic data only (CR-26).

-- Roles that may approve charges. Must match RolePermissions (charges.approve); a test checks they agree.
CREATE FUNCTION fleetops.charge_approver_roles()
    RETURNS text[]
    LANGUAGE sql
    IMMUTABLE
    SET search_path = pg_catalog, pg_temp
    AS $$ SELECT ARRAY['owner', 'accounting']::text[] $$;
REVOKE ALL ON FUNCTION fleetops.charge_approver_roles() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION fleetops.charge_approver_roles() TO fleetops_app;

CREATE TABLE fleetops.charge (
    id                      uuid          NOT NULL DEFAULT gen_random_uuid(),
    organization_id         uuid          NOT NULL,
    load_id                 uuid          NOT NULL,
    charge_type             text          NOT NULL CHECK (charge_type IN ('line_haul', 'fuel_surcharge', 'detention', 'layover',
                                              'lumper', 'extra_stop', 'tonu', 'tolls', 'driver_assistance', 'redelivery', 'other')),
    description             text          CHECK (description IS NULL OR (length(description) BETWEEN 1 AND 200
                                                 AND description = btrim(description) AND description !~ '[[:cntrl:]]')),
    stop_id                 uuid,
    period_start            timestamptz,
    period_end              timestamptz,
    external_reference      text          CHECK (external_reference IS NULL OR (length(external_reference) BETWEEN 1 AND 60
                                                 AND external_reference = btrim(external_reference) AND external_reference !~ '[[:cntrl:]]')),
    evidence_note           text          CHECK (evidence_note IS NULL OR (length(evidence_note) BETWEEN 1 AND 500
                                                 AND evidence_note !~ '[[:cntrl:]]')),
    quantity                numeric(12,3) NOT NULL CHECK (quantity > 0),
    unit_amount             numeric(14,2) NOT NULL CHECK (unit_amount > 0),
    amount                  numeric(14,2) NOT NULL CHECK (amount > 0),
    currency                text          NOT NULL CHECK (currency IN ('CAD', 'USD')),
    taxable                 boolean       NOT NULL,
    status                  text          NOT NULL DEFAULT 'proposed' CHECK (status IN ('proposed', 'approved', 'rejected', 'voided')),
    revises_charge_id       uuid,
    duplicate_confirmed     boolean       NOT NULL DEFAULT false,
    duplicate_reason        text          CHECK (duplicate_reason IS NULL OR (length(duplicate_reason) BETWEEN 1 AND 200
                                                 AND duplicate_reason !~ '[[:cntrl:]]')),
    proposed_by_membership  uuid          NOT NULL,
    proposed_at             timestamptz   NOT NULL DEFAULT now(),
    updated_by_membership   uuid          NOT NULL,
    updated_at              timestamptz   NOT NULL DEFAULT now(),
    decided_by_membership   uuid,
    decided_at              timestamptz,
    decision_reason         text          CHECK (decision_reason IS NULL OR decision_reason IN
                                                 ('not_supported_by_evidence', 'not_in_agreement', 'wrong_amount', 'duplicate', 'other')),
    decision_text           text          CHECK (decision_text IS NULL OR (length(decision_text) BETWEEN 1 AND 200 AND decision_text !~ '[[:cntrl:]]')),
    approved_terms_version  integer,
    self_approved           boolean       NOT NULL DEFAULT false,
    self_approval_reason    text          CHECK (self_approval_reason IS NULL OR (length(self_approval_reason) BETWEEN 1 AND 200
                                                 AND self_approval_reason !~ '[[:cntrl:]]')),
    voided_by_membership    uuid,
    voided_at               timestamptz,
    void_reason             text          CHECK (void_reason IS NULL OR void_reason IN ('entry_error', 'duplicate', 'customer_disputed', 'other')),
    void_text               text          CHECK (void_text IS NULL OR (length(void_text) BETWEEN 1 AND 200 AND void_text !~ '[[:cntrl:]]')),
    version                 integer       NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT charge_org_id_unique UNIQUE (organization_id, id),
    -- One rounding step, documented here: amount = round(quantity x unit amount, 2), half away from zero (= half-up,
    -- since amounts are positive). The API computes the same with BigDecimal HALF_UP; this check proves they agree.
    CONSTRAINT charge_amount_is_quantity_times_unit CHECK (amount = round(quantity * unit_amount, 2)),
    CONSTRAINT charge_period_complete CHECK ((period_start IS NULL) = (period_end IS NULL)
                                             AND (period_start IS NULL OR period_end > period_start)),
    CONSTRAINT charge_other_has_description CHECK (charge_type <> 'other' OR description IS NOT NULL),
    CONSTRAINT charge_duplicate_reason CHECK (duplicate_confirmed = (duplicate_reason IS NOT NULL)),
    -- Separation of duties: nobody approves their own charge, except through the audited sole-approver exception.
    -- Rejecting one's own proposal (taking it back) adds no money, so it is allowed.
    CONSTRAINT charge_no_self_decision CHECK (decided_by_membership IS NULL OR decided_by_membership <> proposed_by_membership
                                              OR status = 'rejected'
                                              OR (self_approved AND status IN ('approved', 'voided') AND self_approval_reason IS NOT NULL)),
    CONSTRAINT charge_self_approval_shape CHECK (self_approved = (self_approval_reason IS NOT NULL)),
    CONSTRAINT charge_decision_shape CHECK (
        (status = 'proposed' AND decided_by_membership IS NULL AND decision_reason IS NULL AND approved_terms_version IS NULL)
        OR (status = 'approved' AND decided_by_membership IS NOT NULL AND decision_reason IS NULL AND approved_terms_version IS NOT NULL)
        OR (status = 'rejected' AND decided_by_membership IS NOT NULL AND decision_reason IS NOT NULL)
        OR (status = 'voided' AND decided_by_membership IS NOT NULL AND approved_terms_version IS NOT NULL)),
    CONSTRAINT charge_decision_text CHECK (decision_reason IS DISTINCT FROM 'other' OR decision_text IS NOT NULL),
    CONSTRAINT charge_void_shape CHECK ((status = 'voided') = (voided_by_membership IS NOT NULL AND void_reason IS NOT NULL)
                                        AND (void_reason IS DISTINCT FROM 'other' OR void_text IS NOT NULL)),
    CONSTRAINT charge_load_fk FOREIGN KEY (organization_id, load_id) REFERENCES fleetops.freight_load (organization_id, id),
    CONSTRAINT charge_stop_fk FOREIGN KEY (organization_id, stop_id) REFERENCES fleetops.load_stop (organization_id, id),
    CONSTRAINT charge_revises_fk FOREIGN KEY (organization_id, revises_charge_id) REFERENCES fleetops.charge (organization_id, id),
    CONSTRAINT charge_proposed_by_fk FOREIGN KEY (organization_id, proposed_by_membership) REFERENCES fleetops.membership (organization_id, id),
    CONSTRAINT charge_updated_by_fk FOREIGN KEY (organization_id, updated_by_membership) REFERENCES fleetops.membership (organization_id, id),
    CONSTRAINT charge_decided_by_fk FOREIGN KEY (organization_id, decided_by_membership) REFERENCES fleetops.membership (organization_id, id),
    CONSTRAINT charge_voided_by_fk FOREIGN KEY (organization_id, voided_by_membership) REFERENCES fleetops.membership (organization_id, id)
);
CREATE INDEX charge_load_idx ON fleetops.charge (organization_id, load_id, proposed_at, id);
-- A rejected charge is revised at most once (the chain stays a line, not a tree).
CREATE UNIQUE INDEX charge_revised_once ON fleetops.charge (organization_id, revises_charge_id) WHERE revises_charge_id IS NOT NULL;

ALTER TABLE fleetops.charge ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.charge FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.charge
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());
REVOKE DELETE, TRUNCATE ON fleetops.charge FROM fleetops_app;
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.charge
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();

-- The lifecycle and what may change, whatever the API does.
CREATE FUNCTION fleetops.check_charge_change()
    RETURNS trigger
    LANGUAGE plpgsql
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_stop_load uuid;
    v_revised_status text;
    v_revised_load uuid;
BEGIN
    IF NEW.stop_id IS NOT NULL THEN
        SELECT load_id INTO v_stop_load FROM fleetops.load_stop WHERE organization_id = NEW.organization_id AND id = NEW.stop_id;
        IF v_stop_load IS DISTINCT FROM NEW.load_id THEN
            RAISE EXCEPTION 'the stop must belong to the charge''s load' USING ERRCODE = 'FO409';
        END IF;
    END IF;
    IF TG_OP = 'INSERT' THEN
        IF NEW.status <> 'proposed' OR NEW.version <> 0 THEN
            RAISE EXCEPTION 'a charge starts as proposed, version 0' USING ERRCODE = 'FO409';
        END IF;
        IF NEW.revises_charge_id IS NOT NULL THEN
            SELECT status, load_id INTO v_revised_status, v_revised_load FROM fleetops.charge
            WHERE organization_id = NEW.organization_id AND id = NEW.revises_charge_id;
            IF v_revised_status IS DISTINCT FROM 'rejected' OR v_revised_load IS DISTINCT FROM NEW.load_id THEN
                RAISE EXCEPTION 'only a rejected charge of the same load can be revised' USING ERRCODE = 'FO409';
            END IF;
        END IF;
        RETURN NEW;
    END IF;
    IF NEW.version <> OLD.version + 1 THEN
        RAISE EXCEPTION 'a charge change must raise the version by one' USING ERRCODE = 'FO409';
    END IF;
    IF NEW.organization_id <> OLD.organization_id OR NEW.load_id <> OLD.load_id OR NEW.proposed_by_membership <> OLD.proposed_by_membership
       OR NEW.proposed_at <> OLD.proposed_at OR NEW.revises_charge_id IS DISTINCT FROM OLD.revises_charge_id THEN
        RAISE EXCEPTION 'a charge keeps its load, proposer and revision link' USING ERRCODE = 'FO409';
    END IF;
    IF NOT ((OLD.status = 'proposed' AND NEW.status IN ('proposed', 'approved', 'rejected'))
            OR (OLD.status = 'approved' AND NEW.status = 'voided')) THEN
        RAISE EXCEPTION 'charge status % cannot become %', OLD.status, NEW.status USING ERRCODE = 'FO409';
    END IF;
    -- Money and what the charge is about change only while it is proposed.
    IF NEW.status <> 'proposed' AND (NEW.charge_type, NEW.description, NEW.stop_id, NEW.period_start, NEW.period_end,
            NEW.external_reference, NEW.evidence_note, NEW.quantity, NEW.unit_amount, NEW.amount, NEW.currency, NEW.taxable)
            IS DISTINCT FROM (OLD.charge_type, OLD.description, OLD.stop_id, OLD.period_start, OLD.period_end,
            OLD.external_reference, OLD.evidence_note, OLD.quantity, OLD.unit_amount, OLD.amount, OLD.currency, OLD.taxable) THEN
        RAISE EXCEPTION 'only a proposed charge can be edited' USING ERRCODE = 'FO409';
    END IF;
    IF OLD.status = 'approved' AND (NEW.decided_by_membership, NEW.decided_at, NEW.approved_terms_version, NEW.self_approved)
            IS DISTINCT FROM (OLD.decided_by_membership, OLD.decided_at, OLD.approved_terms_version, OLD.self_approved) THEN
        RAISE EXCEPTION 'an approval is never rewritten' USING ERRCODE = 'FO409';
    END IF;
    RETURN NEW;
END
$$;
REVOKE ALL ON FUNCTION fleetops.check_charge_change() FROM PUBLIC, fleetops_app, fleetops_readonly;
CREATE TRIGGER ab_check_charge_change BEFORE INSERT OR UPDATE ON fleetops.charge
    FOR EACH ROW EXECUTE FUNCTION fleetops.check_charge_change();

-- ---------------------------------------------------------------------------------------------
-- History: an insert-only snapshot of every change, written only by the trigger below.
CREATE TABLE fleetops.charge_event (
    id               uuid        NOT NULL DEFAULT gen_random_uuid(),
    organization_id  uuid        NOT NULL,
    charge_id        uuid        NOT NULL,
    charge_version   integer     NOT NULL,
    action           text        NOT NULL CHECK (action IN ('proposed', 'updated', 'approved', 'self_approved', 'rejected', 'voided')),
    snapshot         jsonb       NOT NULL,
    by_membership    uuid        NOT NULL,
    occurred_at      timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (id),
    CONSTRAINT charge_event_once UNIQUE (organization_id, charge_id, charge_version),
    CONSTRAINT charge_event_charge_fk FOREIGN KEY (organization_id, charge_id) REFERENCES fleetops.charge (organization_id, id),
    CONSTRAINT charge_event_by_fk FOREIGN KEY (organization_id, by_membership) REFERENCES fleetops.membership (organization_id, id)
);
ALTER TABLE fleetops.charge_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.charge_event FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.charge_event
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());
REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON fleetops.charge_event FROM fleetops_app;
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.charge_event
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();

ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_action_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_action_check CHECK (action IN (
    'invitation.created', 'invitation.revoked', 'invitation.accepted',
    'membership.roles_changed', 'membership.removed', 'membership.left',
    'organization.provisioned', 'organization.status_changed',
    'session.signed_in', 'session.signed_out', 'session.signed_out_everywhere', 'session.token_revocation_result',
    'order.created', 'assignment.created', 'load.status_changed', 'stop_event.recorded',
    'document.uploaded', 'document.blocked',
    'customer.created', 'customer.updated', 'order.customer_set', 'order.terms_set',
    'charge.proposed', 'charge.updated', 'charge.approved', 'charge.self_approved', 'charge.rejected', 'charge.voided',
    'billing.self_approval_enabled', 'billing.self_approval_disabled', 'billing.self_approval_suspended',
    'request.refused'));
ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_target_type_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_target_type_check
    CHECK (target_type IN ('invitation', 'membership', 'organization', 'freight_order', 'load_assignment',
                           'freight_load', 'stop_event', 'document', 'customer', 'charge'));

CREATE FUNCTION fleetops.record_charge_event()
    RETURNS trigger
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_actor uuid := nullif(current_setting('app.user_id', true), '')::uuid;
    v_context text := current_setting('app.org_id', true);
    v_action text;
    v_by uuid;
    v_code text;
BEGIN
    IF TG_OP = 'INSERT' THEN
        v_action := 'proposed'; v_by := NEW.proposed_by_membership;
    ELSIF NEW.status = 'approved' AND OLD.status = 'proposed' THEN
        v_action := CASE WHEN NEW.self_approved THEN 'self_approved' ELSE 'approved' END; v_by := NEW.decided_by_membership;
    ELSIF NEW.status = 'rejected' THEN
        v_action := 'rejected'; v_by := NEW.decided_by_membership; v_code := NEW.decision_reason;
    ELSIF NEW.status = 'voided' THEN
        v_action := 'voided'; v_by := NEW.voided_by_membership; v_code := NEW.void_reason;
    ELSE
        v_action := 'updated'; v_by := NEW.updated_by_membership;
    END IF;
    PERFORM set_config('app.org_id', NEW.organization_id::text, true);
    INSERT INTO fleetops.charge_event (organization_id, charge_id, charge_version, action, snapshot, by_membership)
    VALUES (NEW.organization_id, NEW.id, NEW.version, v_action, to_jsonb(NEW) - 'organization_id', v_by);
    PERFORM set_config('app.org_id', coalesce(v_context, ''), true);
    PERFORM fleetops.write_audit_event(NEW.organization_id,
        CASE WHEN v_actor IS NULL THEN 'system' ELSE 'person' END, v_actor,
        'charge.' || v_action, 'succeeded', 'charge', NEW.id,
        CASE WHEN v_code IS NULL THEN '{}'::jsonb ELSE jsonb_build_object('code', v_code) END);
    RETURN NULL;
END
$$;
REVOKE ALL ON FUNCTION fleetops.record_charge_event() FROM PUBLIC, fleetops_app, fleetops_readonly;
CREATE TRIGGER zz_record_charge_event AFTER INSERT OR UPDATE ON fleetops.charge
    FOR EACH ROW EXECUTE FUNCTION fleetops.record_charge_event();

-- ---------------------------------------------------------------------------------------------
-- The sole-approver exception (founder decisions on #121, 12 Dec 2026).
CREATE TABLE fleetops.billing_policy (
    organization_id              uuid        NOT NULL,
    self_approval_enabled        boolean     NOT NULL DEFAULT false,
    -- The only member who could approve when the exception was turned on; it applies only while that stays true.
    sole_approver_membership     uuid,
    changed_by_membership        uuid,
    change_reason                text        CHECK (change_reason IS NULL OR (length(change_reason) BETWEEN 1 AND 200
                                                    AND change_reason !~ '[[:cntrl:]]')),
    changed_at                   timestamptz NOT NULL DEFAULT now(),
    suspended_at                 timestamptz,
    version                      integer     NOT NULL DEFAULT 0,
    PRIMARY KEY (organization_id),
    CONSTRAINT billing_policy_org_fk FOREIGN KEY (organization_id) REFERENCES fleetops.organization (id),
    CONSTRAINT billing_policy_sole_fk FOREIGN KEY (organization_id, sole_approver_membership) REFERENCES fleetops.membership (organization_id, id),
    CONSTRAINT billing_policy_changed_by_fk FOREIGN KEY (organization_id, changed_by_membership) REFERENCES fleetops.membership (organization_id, id),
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
    ELSIF NOT NEW.self_approval_enabled AND TG_OP = 'UPDATE' AND OLD.self_approval_enabled THEN
        v_action := CASE WHEN NEW.suspended_at IS NOT NULL AND OLD.suspended_at IS DISTINCT FROM NEW.suspended_at
                         THEN 'billing.self_approval_suspended' ELSE 'billing.self_approval_disabled' END;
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

-- Any change to who may approve suspends the exception in the same transaction as the change. Approval locks the
-- policy row, so a role change and an approval can't interleave: one waits for the other.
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
