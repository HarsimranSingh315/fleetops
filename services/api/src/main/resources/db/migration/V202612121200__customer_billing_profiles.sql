-- WF-04 A2 (#113): customer billing profiles, their revisions, and the order -> customer association.
--
-- * customer: one billing party of an organization. Only the legal name is required, so an incomplete profile
--   can be saved; what's missing becomes a readiness blocker (#115). Optimistic concurrency via version.
-- * customer_revision: insert-only copy of every saved version (written by trigger), so historical commercial
--   terms are preserved. Invoices (WF-04 C) will point at the revision they used.
-- * order_customer: which customer pays for an order. Owned by the billing module (no change to dispatch
--   tables). Existing orders have no row: no customer is ever assigned by default.
-- No cross-border fields (XB-01). Synthetic data only (CR-26).

-- For the duplicate check: the legal name without case, punctuation or company suffixes. One definition, used
-- by the generated column and by the API's duplicate query.
CREATE FUNCTION fleetops.customer_name_key(p_name text)
    RETURNS text
    LANGUAGE sql
    IMMUTABLE
    PARALLEL SAFE
    SET search_path = pg_catalog, pg_temp
    AS $$
SELECT btrim(regexp_replace(regexp_replace(regexp_replace(lower(p_name), '[^a-z0-9 ]', ' ', 'g'),
       '\m(inc|ltd|llc|corp|co|limited|incorporated|corporation|company|ltee)\M', ' ', 'g'), '\s+', ' ', 'g'))
$$;
REVOKE ALL ON FUNCTION fleetops.customer_name_key(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION fleetops.customer_name_key(text) TO fleetops_app;

CREATE TABLE fleetops.customer (
    id                     uuid        NOT NULL DEFAULT gen_random_uuid(),
    organization_id        uuid        NOT NULL REFERENCES fleetops.organization (id),
    legal_name             text        NOT NULL CHECK (length(legal_name) BETWEEN 1 AND 200 AND legal_name = btrim(legal_name)
                                                       AND legal_name !~ '[[:cntrl:]]'),
    operating_name         text        CHECK (operating_name IS NULL OR (length(operating_name) BETWEEN 1 AND 200
                                                       AND operating_name = btrim(operating_name) AND operating_name !~ '[[:cntrl:]]')),
    -- The carrier's own customer number or code, unique in the organization (case-insensitive) when present.
    reference              text        CHECK (reference IS NULL OR (length(reference) BETWEEN 1 AND 40
                                                       AND reference = btrim(reference) AND reference !~ '[[:cntrl:]]')),
    customer_type          text        NOT NULL DEFAULT 'other'
                                       CHECK (customer_type IN ('shipper', 'broker', 'freight_forwarder', 'other')),
    billing_email          text        CHECK (billing_email IS NULL OR (length(billing_email) <= 254
                                                       AND billing_email ~ '^[^@[:space:][:cntrl:]]+@[^@[:space:][:cntrl:]]+\.[^@[:space:][:cntrl:]]+$')),
    ap_contact_name        text        CHECK (ap_contact_name IS NULL OR (length(ap_contact_name) BETWEEN 1 AND 120
                                                       AND ap_contact_name !~ '[[:cntrl:]]')),
    ap_contact_phone       text        CHECK (ap_contact_phone IS NULL OR ap_contact_phone ~ '^\+?[0-9 ().-]{7,25}$'),
    address_line1          text        CHECK (address_line1 IS NULL OR (length(address_line1) BETWEEN 1 AND 120 AND address_line1 !~ '[[:cntrl:]]')),
    address_line2          text        CHECK (address_line2 IS NULL OR (length(address_line2) BETWEEN 1 AND 120 AND address_line2 !~ '[[:cntrl:]]')),
    city                   text        CHECK (city IS NULL OR (length(city) BETWEEN 1 AND 80 AND city !~ '[[:cntrl:]]')),
    region                 text        CHECK (region IS NULL OR region ~ '^[A-Z]{2}$'),
    postal_code            text        CHECK (postal_code IS NULL OR (length(postal_code) BETWEEN 3 AND 12 AND postal_code ~ '^[A-Za-z0-9 -]+$')),
    country                text        CHECK (country IS NULL OR country IN ('CA', 'US')),
    billing_currency       text        CHECK (billing_currency IS NULL OR billing_currency IN ('CAD', 'USD')),
    payment_terms_days     integer     CHECK (payment_terms_days IS NULL OR payment_terms_days BETWEEN 0 AND 180),
    required_documents     text[]      NOT NULL DEFAULT ARRAY['pod']::text[]
                                       CHECK (required_documents <@ ARRAY['pod', 'bol', 'rate_confirmation', 'lumper_receipt',
                                                                          'scale_ticket', 'other_receipt']::text[]),
    billing_instructions   text        CHECK (billing_instructions IS NULL OR length(billing_instructions) BETWEEN 1 AND 1000),
    status                 text        NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'inactive')),
    -- For the duplicate check: the legal name without case, punctuation or company suffixes.
    name_key               text        GENERATED ALWAYS AS (fleetops.customer_name_key(legal_name)) STORED,
    version                integer     NOT NULL DEFAULT 0,
    created_by_membership  uuid        NOT NULL,
    created_at             timestamptz NOT NULL DEFAULT now(),
    updated_by_membership  uuid        NOT NULL,
    updated_at             timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (id),
    CONSTRAINT customer_org_id_unique UNIQUE (organization_id, id),
    CONSTRAINT customer_created_by_fk FOREIGN KEY (organization_id, created_by_membership)
        REFERENCES fleetops.membership (organization_id, id),
    CONSTRAINT customer_updated_by_fk FOREIGN KEY (organization_id, updated_by_membership)
        REFERENCES fleetops.membership (organization_id, id)
);

CREATE UNIQUE INDEX customer_reference_unique ON fleetops.customer (organization_id, lower(reference)) WHERE reference IS NOT NULL;
CREATE INDEX customer_name_key_idx ON fleetops.customer (organization_id, name_key);
CREATE INDEX customer_sort_idx ON fleetops.customer (organization_id, lower(legal_name), id);

ALTER TABLE fleetops.customer ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.customer FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.customer
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());
REVOKE DELETE, TRUNCATE ON fleetops.customer FROM fleetops_app;
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.customer
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();

-- Every update raises the version by exactly one (the API checks the expected version first).
CREATE FUNCTION fleetops.check_customer_version()
    RETURNS trigger
    LANGUAGE plpgsql
    SET search_path = pg_catalog, pg_temp
    AS $$
BEGIN
    IF NEW.version <> OLD.version + 1 THEN
        RAISE EXCEPTION 'a customer update must raise the version by one' USING ERRCODE = 'FO409';
    END IF;
    IF NEW.organization_id <> OLD.organization_id OR NEW.created_by_membership <> OLD.created_by_membership
       OR NEW.created_at <> OLD.created_at THEN
        RAISE EXCEPTION 'a customer keeps its organization and creation details' USING ERRCODE = 'FO409';
    END IF;
    RETURN NEW;
END
$$;
REVOKE ALL ON FUNCTION fleetops.check_customer_version() FROM PUBLIC, fleetops_app, fleetops_readonly;
CREATE TRIGGER ab_check_customer_version BEFORE UPDATE ON fleetops.customer
    FOR EACH ROW EXECUTE FUNCTION fleetops.check_customer_version();

-- ---------------------------------------------------------------------------------------------
-- Revisions: an insert-only copy of each saved version, written only by the trigger below.
CREATE TABLE fleetops.customer_revision (
    id                   uuid        NOT NULL DEFAULT gen_random_uuid(),
    organization_id      uuid        NOT NULL,
    customer_id          uuid        NOT NULL,
    version              integer     NOT NULL,
    profile              jsonb       NOT NULL,
    saved_by_membership  uuid        NOT NULL,
    saved_at             timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (id),
    CONSTRAINT customer_revision_org_id_unique UNIQUE (organization_id, id),
    CONSTRAINT customer_revision_once UNIQUE (organization_id, customer_id, version),
    CONSTRAINT customer_revision_customer_fk FOREIGN KEY (organization_id, customer_id)
        REFERENCES fleetops.customer (organization_id, id)
);
ALTER TABLE fleetops.customer_revision ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.customer_revision FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.customer_revision
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());
REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON fleetops.customer_revision FROM fleetops_app;
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.customer_revision
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();

CREATE FUNCTION fleetops.record_customer_revision()
    RETURNS trigger
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_actor uuid := nullif(current_setting('app.user_id', true), '')::uuid;
    v_context text := current_setting('app.org_id', true);
BEGIN
    -- As the table owner, under forced row-level security: write for exactly this row's organization, then put
    -- the caller's tenant setting back (as refuse_writes_unless_active does).
    PERFORM set_config('app.org_id', NEW.organization_id::text, true);
    INSERT INTO fleetops.customer_revision (organization_id, customer_id, version, profile, saved_by_membership)
    VALUES (NEW.organization_id, NEW.id, NEW.version,
            to_jsonb(NEW) - 'organization_id' - 'name_key' - 'created_by_membership' - 'created_at',
            NEW.updated_by_membership);
    PERFORM set_config('app.org_id', coalesce(v_context, ''), true);
    PERFORM fleetops.write_audit_event(NEW.organization_id,
        CASE WHEN v_actor IS NULL THEN 'system' ELSE 'person' END, v_actor,
        CASE WHEN TG_OP = 'INSERT' THEN 'customer.created' ELSE 'customer.updated' END,
        'succeeded', 'customer', NEW.id, '{}');
    RETURN NULL;
END
$$;
REVOKE ALL ON FUNCTION fleetops.record_customer_revision() FROM PUBLIC, fleetops_app, fleetops_readonly;
CREATE TRIGGER zz_record_customer_revision AFTER INSERT OR UPDATE ON fleetops.customer
    FOR EACH ROW EXECUTE FUNCTION fleetops.record_customer_revision();

-- ---------------------------------------------------------------------------------------------
-- Which customer pays for an order (order level). Changing it is allowed while nothing is invoiced
-- (invoices come with WF-04 C, which will refuse the change then).
CREATE TABLE fleetops.order_customer (
    organization_id     uuid        NOT NULL,
    order_id            uuid        NOT NULL,
    customer_id         uuid        NOT NULL,
    set_by_membership   uuid        NOT NULL,
    set_at              timestamptz NOT NULL DEFAULT now(),
    version             integer     NOT NULL DEFAULT 0,
    PRIMARY KEY (organization_id, order_id),
    CONSTRAINT order_customer_order_fk FOREIGN KEY (organization_id, order_id)
        REFERENCES fleetops.freight_order (organization_id, id),
    CONSTRAINT order_customer_customer_fk FOREIGN KEY (organization_id, customer_id)
        REFERENCES fleetops.customer (organization_id, id),
    CONSTRAINT order_customer_set_by_fk FOREIGN KEY (organization_id, set_by_membership)
        REFERENCES fleetops.membership (organization_id, id)
);
CREATE INDEX order_customer_customer_idx ON fleetops.order_customer (organization_id, customer_id);
ALTER TABLE fleetops.order_customer ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.order_customer FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.order_customer
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());
REVOKE DELETE, TRUNCATE ON fleetops.order_customer FROM fleetops_app;
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.order_customer
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();

-- ---------------------------------------------------------------------------------------------
-- Audit (SEC-08): IDs only.
ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_action_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_action_check CHECK (action IN (
    'invitation.created', 'invitation.revoked', 'invitation.accepted',
    'membership.roles_changed', 'membership.removed', 'membership.left',
    'organization.provisioned', 'organization.status_changed',
    'session.signed_in', 'session.signed_out', 'session.signed_out_everywhere', 'session.token_revocation_result',
    'order.created', 'assignment.created', 'load.status_changed', 'stop_event.recorded',
    'document.uploaded', 'document.blocked',
    'customer.created', 'customer.updated', 'order.customer_set',
    'request.refused'));
ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_target_type_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_target_type_check
    CHECK (target_type IN ('invitation', 'membership', 'organization', 'freight_order', 'load_assignment',
                           'freight_load', 'stop_event', 'document', 'customer'));

CREATE FUNCTION fleetops.audit_order_customer()
    RETURNS trigger
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_actor uuid := nullif(current_setting('app.user_id', true), '')::uuid;
BEGIN
    IF TG_OP = 'UPDATE' AND NEW.customer_id = OLD.customer_id THEN
        RETURN NULL;
    END IF;
    PERFORM fleetops.write_audit_event(NEW.organization_id,
        CASE WHEN v_actor IS NULL THEN 'system' ELSE 'person' END, v_actor,
        'order.customer_set', 'succeeded', 'freight_order', NEW.order_id, '{}');
    RETURN NULL;
END
$$;
REVOKE ALL ON FUNCTION fleetops.audit_order_customer() FROM PUBLIC, fleetops_app, fleetops_readonly;
CREATE TRIGGER zz_audit_order_customer AFTER INSERT OR UPDATE ON fleetops.order_customer
    FOR EACH ROW EXECUTE FUNCTION fleetops.audit_order_customer();
