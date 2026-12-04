-- ID-1 (#60): identity mapping, account status, suspended memberships, own-membership visibility,
-- and the operator bootstrap function. ADR-0005, ADR-0004 part 3, CR-28, PLT-02, PLT-03.

-- ---------------------------------------------------------------------------------------------
-- Account status: a disabled account is refused on its next request, whatever Auth0 says.
ALTER TABLE fleetops.user_account
    ADD COLUMN status text NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'disabled'));

-- Memberships can be suspended (kept, but no access) as well as removed.
ALTER TABLE fleetops.membership DROP CONSTRAINT membership_status_check;
ALTER TABLE fleetops.membership
    ADD CONSTRAINT membership_status_check CHECK (status IN ('active', 'suspended', 'removed'));

-- ---------------------------------------------------------------------------------------------
-- External identities: issuer + subject from a validated access token -> FleetOps user.
-- Accounts are never linked by email. A row is visible only while the API has set exactly that
-- issuer and subject for the current transaction (app.idp_issuer / app.idp_subject, SET LOCAL).
CREATE FUNCTION fleetops.current_idp_issuer() RETURNS text
    LANGUAGE sql STABLE PARALLEL SAFE
    AS $$ SELECT nullif(current_setting('app.idp_issuer', true), '') $$;

CREATE FUNCTION fleetops.current_idp_subject() RETURNS text
    LANGUAGE sql STABLE PARALLEL SAFE
    AS $$ SELECT nullif(current_setting('app.idp_subject', true), '') $$;

CREATE TABLE fleetops.external_identity (
    issuer      text        NOT NULL CHECK (length(issuer) BETWEEN 1 AND 500),
    subject     text        NOT NULL CHECK (length(subject) BETWEEN 1 AND 500),
    user_id     uuid        NOT NULL REFERENCES fleetops.user_account (id),
    created_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (issuer, subject)
);

CREATE INDEX external_identity_user_idx ON fleetops.external_identity (user_id);

ALTER TABLE fleetops.external_identity ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.external_identity FORCE ROW LEVEL SECURITY;
CREATE POLICY current_identity_only ON fleetops.external_identity
    USING (issuer = fleetops.current_idp_issuer() AND subject = fleetops.current_idp_subject())
    WITH CHECK (issuer = fleetops.current_idp_issuer() AND subject = fleetops.current_idp_subject());

-- The person behind the current identity can read their own account (to check its status).
CREATE POLICY current_identity_account ON fleetops.user_account FOR SELECT
    USING (EXISTS (SELECT 1 FROM fleetops.external_identity e WHERE e.user_id = user_account.id));

-- ---------------------------------------------------------------------------------------------
-- Choosing an organization: with NO organization selected, a person may list their own active
-- memberships, their roles and those organizations' names (the organization picker, PLT-02).
-- Once an organization is selected these policies don't apply, so the person sees only that one.
CREATE POLICY own_memberships_without_tenant ON fleetops.membership FOR SELECT
    USING (fleetops.current_org_id() IS NULL
           AND user_id = fleetops.current_user_id()
           AND status = 'active');

CREATE POLICY own_roles_without_tenant ON fleetops.membership_role FOR SELECT
    USING (fleetops.current_org_id() IS NULL
           AND EXISTS (SELECT 1 FROM fleetops.membership m
                       WHERE m.organization_id = membership_role.organization_id
                         AND m.id = membership_role.membership_id
                         AND m.user_id = fleetops.current_user_id()
                         AND m.status = 'active'));

CREATE POLICY own_organizations_without_tenant ON fleetops.organization FOR SELECT
    USING (fleetops.current_org_id() IS NULL
           AND status <> 'closed'
           AND EXISTS (SELECT 1 FROM fleetops.membership m
                       WHERE m.organization_id = organization.id
                         AND m.user_id = fleetops.current_user_id()
                         AND m.status = 'active'));

-- ---------------------------------------------------------------------------------------------
-- Bootstrap of the first organization and owner of an environment (identity plan 10.3).
-- Run ONLY by the database administrator through scripts/bootstrap-organization.sh; the API and
-- read-only roles cannot execute it, and there is no HTTP endpoint for it.
CREATE FUNCTION fleetops.bootstrap_organization(
    p_slug text, p_name text, p_owner_email text, p_owner_name text, p_issuer text, p_subject text)
    RETURNS uuid
    LANGUAGE plpgsql AS $$
DECLARE
    v_org uuid := gen_random_uuid();
    v_user uuid := gen_random_uuid();
    v_membership uuid := gen_random_uuid();
BEGIN
    IF EXISTS (SELECT 1 FROM fleetops.organization WHERE slug = p_slug) THEN
        RAISE EXCEPTION 'organization % already exists', p_slug USING ERRCODE = 'unique_violation';
    END IF;
    IF EXISTS (SELECT 1 FROM fleetops.external_identity WHERE issuer = p_issuer AND subject = p_subject) THEN
        RAISE EXCEPTION 'this identity is already linked to an account' USING ERRCODE = 'unique_violation';
    END IF;
    -- Satisfy the RLS policies even when the administrator is not a superuser (managed databases).
    PERFORM set_config('app.org_id', v_org::text, true);
    PERFORM set_config('app.user_id', v_user::text, true);
    PERFORM set_config('app.idp_issuer', p_issuer, true);
    PERFORM set_config('app.idp_subject', p_subject, true);
    INSERT INTO fleetops.organization (id, slug, name) VALUES (v_org, p_slug, p_name);
    INSERT INTO fleetops.user_account (id, email, display_name) VALUES (v_user, p_owner_email, p_owner_name);
    INSERT INTO fleetops.external_identity (issuer, subject, user_id) VALUES (p_issuer, p_subject, v_user);
    INSERT INTO fleetops.membership (id, organization_id, user_id) VALUES (v_membership, v_org, v_user);
    INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (v_org, v_membership, 'owner');
    RAISE NOTICE 'bootstrap: organization % (%) created with owner user %', p_slug, v_org, v_user;
    RETURN v_org;
END
$$;

REVOKE ALL ON FUNCTION fleetops.bootstrap_organization(text, text, text, text, text, text)
    FROM PUBLIC, fleetops_app, fleetops_readonly;
