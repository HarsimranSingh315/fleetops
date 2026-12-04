-- #63: operator-only carrier provisioning (founder decision, 4 Dec 2026). Replaces the ID-1 bootstrap
-- function. PLT-01, PLT-02; ADR-0005 decision 12; docs/engineering/operations/provisioning.md.
--
-- Only the fleetops_operator role (and the database administrator) can execute these functions. They run
-- as the schema owner (SECURITY DEFINER, fixed search_path) and satisfy row-level security by setting the
-- transaction-local tenant, person and identity themselves. Everything happens in the caller's single
-- transaction: any failure leaves nothing behind.

DROP FUNCTION fleetops.bootstrap_organization(text, text, text, text, text, text);

-- Secure operational record of provisioning until the audit log exists (FND-16). Nobody but the
-- database administrator can read it; rows are written only by the functions below.
CREATE TABLE fleetops.provisioning_record (
    id               uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    created_at       timestamptz NOT NULL DEFAULT now(),
    operator         text        NOT NULL DEFAULT session_user,
    slug             text        NOT NULL,
    outcome          text        NOT NULL CHECK (outcome IN ('created', 'failed')),
    organization_id  uuid,
    owner_user_id    uuid,
    detail           text        CHECK (length(detail) <= 500)
);

ALTER TABLE fleetops.provisioning_record ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.provisioning_record FORCE ROW LEVEL SECURITY;
CREATE POLICY written_by_provisioning_only ON fleetops.provisioning_record FOR INSERT
    WITH CHECK (current_setting('app.provisioning', true) = 'on');
REVOKE ALL ON fleetops.provisioning_record FROM fleetops_app, fleetops_readonly;

CREATE FUNCTION fleetops.provision_organization(
    p_slug text, p_name text, p_owner_issuer text, p_owner_subject text, p_owner_email text, p_owner_name text)
    RETURNS uuid
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_org uuid := gen_random_uuid();
    v_membership uuid := gen_random_uuid();
    v_user uuid;
    v_status text;
BEGIN
    IF p_slug IS NULL OR p_owner_issuer IS NULL OR p_owner_subject IS NULL THEN
        RAISE EXCEPTION 'slug, issuer and subject are required' USING ERRCODE = 'invalid_parameter_value';
    END IF;
    PERFORM set_config('app.org_id', v_org::text, true);
    PERFORM set_config('app.idp_issuer', p_owner_issuer, true);
    PERFORM set_config('app.idp_subject', p_owner_subject, true);
    PERFORM set_config('app.provisioning', 'on', true);

    -- The owner is found by issuer + subject only. Never by email.
    SELECT e.user_id, u.status INTO v_user, v_status
    FROM fleetops.external_identity e JOIN fleetops.user_account u ON u.id = e.user_id;

    IF v_user IS NULL THEN
        v_user := gen_random_uuid();
        PERFORM set_config('app.user_id', v_user::text, true);
        -- A unique-email clash means the address belongs to another account: refused, never linked.
        INSERT INTO fleetops.user_account (id, email, display_name) VALUES (v_user, p_owner_email, p_owner_name);
        INSERT INTO fleetops.external_identity (issuer, subject, user_id) VALUES (p_owner_issuer, p_owner_subject, v_user);
    ELSIF v_status <> 'active' THEN
        RAISE EXCEPTION 'the owner account is disabled' USING ERRCODE = 'check_violation';
    ELSE
        PERFORM set_config('app.user_id', v_user::text, true);
    END IF;

    -- A duplicate slug fails on the unique constraint and the whole call rolls back.
    INSERT INTO fleetops.organization (id, slug, name) VALUES (v_org, p_slug, p_name);
    INSERT INTO fleetops.membership (id, organization_id, user_id) VALUES (v_membership, v_org, v_user);
    INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (v_org, v_membership, 'owner');
    INSERT INTO fleetops.provisioning_record (slug, outcome, organization_id, owner_user_id)
        VALUES (p_slug, 'created', v_org, v_user);
    RETURN v_org;
END
$$;

-- Called by the operator script after a failed provision (in its own transaction), so failures are
-- recorded too. Stores the slug and a short reason only.
CREATE FUNCTION fleetops.record_provisioning_failure(p_slug text, p_detail text)
    RETURNS void
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
BEGIN
    PERFORM set_config('app.provisioning', 'on', true);
    INSERT INTO fleetops.provisioning_record (slug, outcome, detail)
        VALUES (coalesce(p_slug, ''), 'failed', left(p_detail, 500));
END
$$;

REVOKE ALL ON FUNCTION fleetops.provision_organization(text, text, text, text, text, text)
    FROM PUBLIC, fleetops_app, fleetops_readonly;
REVOKE ALL ON FUNCTION fleetops.record_provisioning_failure(text, text)
    FROM PUBLIC, fleetops_app, fleetops_readonly;
GRANT EXECUTE ON FUNCTION fleetops.provision_organization(text, text, text, text, text, text) TO fleetops_operator;
GRANT EXECUTE ON FUNCTION fleetops.record_provisioning_failure(text, text) TO fleetops_operator;
