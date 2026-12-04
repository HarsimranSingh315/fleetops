-- FND-08 (#12): organizations, users and memberships with forced row-level security.
-- PLT-01, PLT-02, SEC-02, SEC-03; ADR-003 (UUID keys, optimistic locking), ADR-004 (RLS).
--
-- Tenant rules for every table in this schema (checked by TenantIsolationTest for future tables too):
--   * a table with organization_id has ROW LEVEL SECURITY enabled AND forced, and a policy;
--   * the policy compares organization_id with fleetops.current_org_id(), which is NULL when no tenant
--     is set, so "no tenant" means "no rows" (deny when unset);
--   * a foreign key from a tenant table to another tenant table includes organization_id (SEC-03).

-- The tenant of the current transaction, or NULL. Set by the API with
-- set_config('app.org_id', <uuid>, true) inside each transaction (FND-09). An empty value (what a
-- pooled connection holds after a transaction ends) counts as unset.
CREATE FUNCTION fleetops.current_org_id() RETURNS uuid
    LANGUAGE sql STABLE PARALLEL SAFE
    AS $$ SELECT nullif(current_setting('app.org_id', true), '')::uuid $$;

-- The signed-in person, or NULL. Lets a user read their own account (FND-12 sets it).
CREATE FUNCTION fleetops.current_user_id() RETURNS uuid
    LANGUAGE sql STABLE PARALLEL SAFE
    AS $$ SELECT nullif(current_setting('app.user_id', true), '')::uuid $$;

-- ---------------------------------------------------------------------------------------------
-- Organizations (PLT-01): one row per carrier. Its own id is its tenant key.
CREATE TABLE fleetops.organization (
    id          uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    slug        text        NOT NULL,
    name        text        NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 200),
    status      text        NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'suspended', 'closed')),
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    version     bigint      NOT NULL DEFAULT 0,
    CONSTRAINT organization_slug_format CHECK (slug ~ '^[a-z0-9][a-z0-9-]{1,38}[a-z0-9]$'),
    CONSTRAINT organization_slug_unique UNIQUE (slug)
);

CREATE FUNCTION fleetops.organization_id_is_immutable() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.id <> OLD.id THEN
        RAISE EXCEPTION 'organization id cannot change' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER organization_id_immutable BEFORE UPDATE OF id ON fleetops.organization
    FOR EACH ROW EXECUTE FUNCTION fleetops.organization_id_is_immutable();

ALTER TABLE fleetops.organization ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.organization FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.organization
    USING (id = fleetops.current_org_id())
    WITH CHECK (id = fleetops.current_org_id());

-- ---------------------------------------------------------------------------------------------
-- People. Not owned by one tenant: one person can belong to several organizations (PLT-02).
-- Visible only to themselves and to organizations they are a member of.
CREATE TABLE fleetops.user_account (
    id            uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    email         text        NOT NULL CHECK (email ~ '^[^@\s]+@[^@\s]+$' AND length(email) <= 320),
    display_name  text        NOT NULL CHECK (length(btrim(display_name)) BETWEEN 1 AND 200),
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    version       bigint      NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX user_account_email_unique ON fleetops.user_account (lower(email));

-- ---------------------------------------------------------------------------------------------
-- Memberships (PLT-02): a person in an organization.
CREATE TABLE fleetops.membership (
    id               uuid        NOT NULL DEFAULT gen_random_uuid(),
    organization_id  uuid        NOT NULL REFERENCES fleetops.organization (id),
    user_id          uuid        NOT NULL REFERENCES fleetops.user_account (id),
    status           text        NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'removed')),
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    version          bigint      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    -- Target for composite foreign keys from other tenant tables (SEC-03).
    CONSTRAINT membership_org_id_unique UNIQUE (organization_id, id),
    CONSTRAINT membership_once_per_org UNIQUE (organization_id, user_id)
);

CREATE INDEX membership_user_idx ON fleetops.membership (user_id);

ALTER TABLE fleetops.membership ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.membership FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.membership
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());

-- A small carrier's dispatcher often also does accounting, so a membership has one or more roles.
CREATE TABLE fleetops.membership_role (
    organization_id  uuid        NOT NULL,
    membership_id    uuid        NOT NULL,
    role             text        NOT NULL CHECK (role IN
                         ('owner', 'admin', 'dispatcher', 'support', 'accounting', 'manager', 'driver')),
    created_at       timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (organization_id, membership_id, role),
    -- SEC-03: the membership must belong to the same organization as this row.
    CONSTRAINT membership_role_membership_fk FOREIGN KEY (organization_id, membership_id)
        REFERENCES fleetops.membership (organization_id, id) ON DELETE CASCADE
);

ALTER TABLE fleetops.membership_role ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.membership_role FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.membership_role
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());

-- user_account's policy reads membership, which has its own RLS: a person is visible to an
-- organization only through an active membership in that organization.
ALTER TABLE fleetops.user_account ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.user_account FORCE ROW LEVEL SECURITY;
CREATE POLICY self_or_member ON fleetops.user_account
    USING (
        id = fleetops.current_user_id()
        OR EXISTS (SELECT 1 FROM fleetops.membership m
                   WHERE m.user_id = user_account.id AND m.status = 'active')
    )
    WITH CHECK (id = fleetops.current_user_id());
