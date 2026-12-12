-- WF-04 A3a (#122, FIN-01/04). Persist a charge against the actual order terms.
-- No backfill: existing orders without reviewed terms must stay blocked.
ALTER TABLE fleetops.freight_load ADD CONSTRAINT charge_load_order_key UNIQUE (organization_id, id, order_id);
ALTER TABLE fleetops.document ADD CONSTRAINT charge_document_load_key UNIQUE (organization_id, load_id, id);

CREATE TABLE fleetops.charge (
    organization_id uuid NOT NULL,
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    load_id uuid NOT NULL,
    order_id uuid NOT NULL,
    terms_version integer NOT NULL,
    charge_type text NOT NULL CHECK (charge_type IN (
        'line_haul', 'fuel_surcharge', 'detention', 'layover', 'lumper', 'extra_stop',
        'tonu', 'toll', 'driver_assistance', 'redelivery', 'other')),
    description text CHECK (length(btrim(description)) BETWEEN 1 AND 300),
    -- Unconstrained inputs with scale checks avoid PostgreSQL silently rounding on assignment.
    quantity numeric NOT NULL DEFAULT 1 CHECK (quantity > 0 AND quantity <= 999999999.999 AND scale(quantity) <= 3),
    unit_amount numeric NOT NULL CHECK (unit_amount > 0 AND unit_amount <= 999999999999.99 AND scale(unit_amount) <= 2),
    amount numeric(14,2) GENERATED ALWAYS AS (round(quantity * unit_amount, 2)) STORED CHECK (amount > 0),
    currency text NOT NULL CHECK (currency IN ('CAD', 'USD')),
    taxable boolean NOT NULL,
    stop_id uuid,
    period_start timestamptz,
    period_end timestamptz,
    external_reference text CHECK (length(btrim(external_reference)) BETWEEN 1 AND 120),
    evidence_id uuid,
    revises_charge_id uuid,
    proposed_by uuid NOT NULL,
    changed_by uuid NOT NULL,
    status text NOT NULL DEFAULT 'proposed' CHECK (status IN ('proposed','approved','rejected','voided','withdrawn')),
    version integer NOT NULL DEFAULT 1,
    reason text CHECK (length(btrim(reason)) BETWEEN 1 AND 300),
    changed_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (organization_id, id),
    UNIQUE (organization_id, load_id, id),
    FOREIGN KEY (organization_id, load_id, order_id) REFERENCES fleetops.freight_load (organization_id, id, order_id),
    FOREIGN KEY (organization_id, order_id, terms_version) REFERENCES fleetops.order_commercial_terms (organization_id, order_id, version),
    FOREIGN KEY (organization_id, load_id, stop_id) REFERENCES fleetops.load_stop (organization_id, load_id, id),
    FOREIGN KEY (organization_id, load_id, evidence_id) REFERENCES fleetops.document (organization_id, load_id, id),
    FOREIGN KEY (organization_id, load_id, revises_charge_id) REFERENCES fleetops.charge (organization_id, load_id, id),
    FOREIGN KEY (organization_id, proposed_by) REFERENCES fleetops.membership (organization_id, id),
    FOREIGN KEY (organization_id, changed_by) REFERENCES fleetops.membership (organization_id, id),
    CHECK ((period_start IS NULL) = (period_end IS NULL) AND period_start < period_end),
    CHECK (charge_type <> 'other' OR (description IS NOT NULL AND evidence_id IS NOT NULL)),
    CHECK (status NOT IN ('rejected','voided') OR reason IS NOT NULL)
);
CREATE INDEX charge_review_idx ON fleetops.charge (organization_id, load_id, charge_type, status);

CREATE TABLE fleetops.charge_event (
    organization_id uuid NOT NULL,
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    charge_id uuid NOT NULL,
    version integer NOT NULL,
    changed_at timestamptz NOT NULL,
    changed_by uuid NOT NULL,
    snapshot jsonb NOT NULL,
    PRIMARY KEY (organization_id, id),
    UNIQUE (organization_id, charge_id, version),
    FOREIGN KEY (organization_id, charge_id) REFERENCES fleetops.charge (organization_id, id),
    FOREIGN KEY (organization_id, changed_by) REFERENCES fleetops.membership (organization_id, id)
);

ALTER TABLE fleetops.charge ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.charge FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.charge
    USING (organization_id = fleetops.current_org_id()) WITH CHECK (organization_id = fleetops.current_org_id());
ALTER TABLE fleetops.charge_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.charge_event FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.charge_event
    USING (organization_id = fleetops.current_org_id()) WITH CHECK (organization_id = fleetops.current_org_id());
-- The API gains write privileges only with the permission-checked command endpoints.
REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON fleetops.charge FROM fleetops_app;
REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON fleetops.charge_event FROM fleetops_app;

CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.charge
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.charge_event
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();

CREATE FUNCTION fleetops.check_charge_version() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    terms fleetops.order_commercial_terms%ROWTYPE;
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.version <> 1 OR NEW.status <> 'proposed' OR NEW.proposed_by <> NEW.changed_by THEN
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
        -- Fail closed until the explicit opt-in policy and membership serialization ship.
        IF NEW.status = 'approved' AND NEW.changed_by IN (OLD.proposed_by, OLD.changed_by) THEN
            RAISE EXCEPTION 'independent approval required' USING ERRCODE = 'FO409';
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
REVOKE ALL ON FUNCTION fleetops.check_charge_version() FROM PUBLIC, fleetops_app, fleetops_readonly;
CREATE TRIGGER ab_check_charge BEFORE INSERT OR UPDATE ON fleetops.charge
    FOR EACH ROW EXECUTE FUNCTION fleetops.check_charge_version();

ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_action_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_action_check CHECK (action IN (
    'invitation.created', 'invitation.revoked', 'invitation.accepted',
    'membership.roles_changed', 'membership.removed', 'membership.left',
    'organization.provisioned', 'organization.status_changed',
    'session.signed_in', 'session.signed_out', 'session.signed_out_everywhere', 'session.token_revocation_result',
    'order.created', 'assignment.created', 'load.status_changed', 'stop_event.recorded',
    'document.uploaded', 'document.blocked',
    'customer.created', 'customer.updated', 'order.customer_set', 'order.terms_set',
    'charge.changed', 'request.refused'));

ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_target_type_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_target_type_check
    CHECK (target_type IN ('invitation', 'membership', 'organization', 'freight_order', 'load_assignment',
                           'freight_load', 'stop_event', 'document', 'customer', 'charge'));

CREATE FUNCTION fleetops.record_charge_event() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    actor uuid := nullif(current_setting('app.user_id', true), '')::uuid;
BEGIN
    INSERT INTO fleetops.charge_event (organization_id, charge_id, version, changed_at, changed_by, snapshot)
    VALUES (NEW.organization_id, NEW.id, NEW.version, NEW.changed_at, NEW.changed_by, to_jsonb(NEW));
    PERFORM fleetops.write_audit_event(NEW.organization_id,
        CASE WHEN actor IS NULL THEN 'system' ELSE 'person' END, actor,
        'charge.changed', 'succeeded', 'charge', NEW.id, jsonb_build_object('code', NEW.status));
    RETURN NULL;
END
$$;
REVOKE ALL ON FUNCTION fleetops.record_charge_event() FROM PUBLIC, fleetops_app, fleetops_readonly;
CREATE TRIGGER zz_record_charge_event AFTER INSERT OR UPDATE ON fleetops.charge
    FOR EACH ROW EXECUTE FUNCTION fleetops.record_charge_event();
