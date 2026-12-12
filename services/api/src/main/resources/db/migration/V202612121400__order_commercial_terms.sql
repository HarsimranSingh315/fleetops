-- WF-04 A2.1 (#120, ADR-0024, CR-32): commercial terms fixed per order, in insert-only versions.
--
-- * order_commercial_terms: one row per version of an order's terms. Every value is copied from the exact
--   customer_revision named on the row (by the trigger below), so the terms can't drift from the profile version
--   they came from and the API can't supply its own values. Version 1 is captured when a billing customer is first
--   set on the order; later versions are amendments with a reason. Rows are never updated or deleted.
-- * Orders that already had a customer before this migration get NO row: nothing is back-filled, because the
--   profile version current at assignment can't be proven. Readiness asks for a review instead
--   (ORDER_TERMS_REVIEW_REQUIRED), and the review records version 1 with reason 'reviewed_existing_order'.
-- * Locking by an issued invoice comes with WF-04 C. Synthetic data only (CR-26).

CREATE TABLE fleetops.order_commercial_terms (
    organization_id        uuid        NOT NULL,
    order_id               uuid        NOT NULL,
    version                integer     NOT NULL CHECK (version >= 1),
    customer_id            uuid        NOT NULL,
    customer_revision_id   uuid        NOT NULL,
    billing_currency       text        CHECK (billing_currency IS NULL OR billing_currency IN ('CAD', 'USD')),
    payment_terms_days     integer     CHECK (payment_terms_days IS NULL OR payment_terms_days BETWEEN 0 AND 180),
    required_documents     text[]      NOT NULL,
    reason_code            text        NOT NULL CHECK (reason_code IN ('initial_capture', 'reviewed_existing_order',
                                           'customer_changed', 'customer_profile_updated', 'entry_error', 'other')),
    reason_text            text        CHECK (reason_text IS NULL OR (length(reason_text) BETWEEN 1 AND 200
                                                                     AND reason_text = btrim(reason_text) AND reason_text !~ '[[:cntrl:]]')),
    created_by_membership  uuid        NOT NULL,
    created_at             timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (organization_id, order_id, version),
    -- The first version is a capture or a review; later versions are amendments with a reason.
    CONSTRAINT order_terms_reason_fits_version CHECK (
        (version = 1 AND reason_code IN ('initial_capture', 'reviewed_existing_order', 'customer_changed'))
        OR (version > 1 AND reason_code NOT IN ('initial_capture', 'reviewed_existing_order'))),
    CONSTRAINT order_terms_other_needs_text CHECK ((reason_code = 'other') = (reason_text IS NOT NULL)),
    CONSTRAINT order_terms_order_fk FOREIGN KEY (organization_id, order_id)
        REFERENCES fleetops.freight_order (organization_id, id),
    CONSTRAINT order_terms_customer_fk FOREIGN KEY (organization_id, customer_id)
        REFERENCES fleetops.customer (organization_id, id),
    CONSTRAINT order_terms_revision_fk FOREIGN KEY (organization_id, customer_revision_id)
        REFERENCES fleetops.customer_revision (organization_id, id),
    CONSTRAINT order_terms_created_by_fk FOREIGN KEY (organization_id, created_by_membership)
        REFERENCES fleetops.membership (organization_id, id)
);
CREATE INDEX order_terms_customer_idx ON fleetops.order_commercial_terms (organization_id, customer_id);

ALTER TABLE fleetops.order_commercial_terms ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.order_commercial_terms FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.order_commercial_terms
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());
-- Insert-only for the API: earlier versions can never be changed or removed.
REVOKE UPDATE, DELETE, TRUNCATE ON fleetops.order_commercial_terms FROM fleetops_app;
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.order_commercial_terms
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();

-- Copies the values from the named revision (whatever the insert supplied), checks that the revision belongs to the
-- named customer, and that versions are consecutive.
CREATE FUNCTION fleetops.fill_order_terms()
    RETURNS trigger
    LANGUAGE plpgsql
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_profile jsonb;
    v_customer uuid;
    v_last integer;
BEGIN
    SELECT r.profile, r.customer_id INTO v_profile, v_customer
    FROM fleetops.customer_revision r
    WHERE r.organization_id = NEW.organization_id AND r.id = NEW.customer_revision_id;
    IF v_customer IS NULL OR v_customer <> NEW.customer_id THEN
        RAISE EXCEPTION 'the terms must come from a revision of the same customer' USING ERRCODE = 'FO409';
    END IF;
    SELECT max(version) INTO v_last FROM fleetops.order_commercial_terms
    WHERE organization_id = NEW.organization_id AND order_id = NEW.order_id;
    IF NEW.version <> coalesce(v_last, 0) + 1 THEN
        RAISE EXCEPTION 'order terms versions are consecutive' USING ERRCODE = 'FO409';
    END IF;
    NEW.billing_currency := v_profile->>'billing_currency';
    NEW.payment_terms_days := (v_profile->>'payment_terms_days')::integer;
    NEW.required_documents := ARRAY(SELECT jsonb_array_elements_text(v_profile->'required_documents'));
    NEW.created_at := now();
    RETURN NEW;
END
$$;
REVOKE ALL ON FUNCTION fleetops.fill_order_terms() FROM PUBLIC, fleetops_app, fleetops_readonly;
CREATE TRIGGER ab_fill_order_terms BEFORE INSERT ON fleetops.order_commercial_terms
    FOR EACH ROW EXECUTE FUNCTION fleetops.fill_order_terms();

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
    'customer.created', 'customer.updated', 'order.customer_set', 'order.terms_set',
    'request.refused'));

CREATE FUNCTION fleetops.audit_order_terms()
    RETURNS trigger
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_actor uuid := nullif(current_setting('app.user_id', true), '')::uuid;
BEGIN
    PERFORM fleetops.write_audit_event(NEW.organization_id,
        CASE WHEN v_actor IS NULL THEN 'system' ELSE 'person' END, v_actor,
        'order.terms_set', 'succeeded', 'freight_order', NEW.order_id,
        jsonb_build_object('code', NEW.reason_code));
    RETURN NULL;
END
$$;
REVOKE ALL ON FUNCTION fleetops.audit_order_terms() FROM PUBLIC, fleetops_app, fleetops_readonly;
CREATE TRIGGER zz_audit_order_terms AFTER INSERT ON fleetops.order_commercial_terms
    FOR EACH ROW EXECUTE FUNCTION fleetops.audit_order_terms();
