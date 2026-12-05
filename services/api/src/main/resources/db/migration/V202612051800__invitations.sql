-- ID-3a (#17): invitations and the last-owner rule. PLT-04, CR-13; identity plan 10.4; ADR-0005.
--
-- * An invitation belongs to one organization, one email address and a set of roles. Only a SHA-256 hash of
--   its token is stored. It expires 7 days after it is made and can be used once.
-- * It is accepted only through fleetops.accept_invitation(), in one transaction: the token is checked and
--   used up, the identity is linked, the membership and roles are created. Or nothing happens.
-- * The caller (the API) has already checked that the signed-in person's email is VERIFIED and equal to
--   the invitation's email. The function checks the equality again. Accounts are never linked by email
--   alone: the identity (issuer + subject) is what gets linked.
-- * An organization always keeps at least one active owner (fleetops.keep_an_owner trigger).

CREATE TABLE fleetops.invitation (
    id                     uuid        NOT NULL DEFAULT gen_random_uuid(),
    organization_id        uuid        NOT NULL REFERENCES fleetops.organization (id),
    email                  text        NOT NULL CHECK (email ~ '^[^@\s]+@[^@\s]+$' AND length(email) <= 320),
    -- Drivers are not invited in ID-3 (driver onboarding comes with the driver app, CR-25).
    roles                  text[]      NOT NULL CHECK (
                               cardinality(roles) BETWEEN 1 AND 6
                               AND roles <@ ARRAY['owner', 'admin', 'dispatcher', 'support', 'accounting', 'manager']),
    token_hash             text        NOT NULL CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    invited_by_membership  uuid        NOT NULL,
    status                 text        NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'accepted', 'revoked')),
    created_at             timestamptz NOT NULL DEFAULT now(),
    expires_at             timestamptz NOT NULL,
    accepted_at            timestamptz,
    accepted_by_user       uuid        REFERENCES fleetops.user_account (id),
    revoked_at             timestamptz,
    PRIMARY KEY (id),
    CONSTRAINT invitation_org_id_unique UNIQUE (organization_id, id),
    CONSTRAINT invitation_token_unique UNIQUE (token_hash),
    -- SEC-03: the inviter is a membership of the same organization.
    CONSTRAINT invitation_inviter_fk FOREIGN KEY (organization_id, invited_by_membership)
        REFERENCES fleetops.membership (organization_id, id),
    CONSTRAINT invitation_lifetime_check CHECK (expires_at > created_at AND expires_at <= created_at + interval '7 days'),
    CONSTRAINT invitation_accepted_check CHECK ((status = 'accepted') = (accepted_at IS NOT NULL AND accepted_by_user IS NOT NULL)),
    CONSTRAINT invitation_revoked_check CHECK ((status = 'revoked') = (revoked_at IS NOT NULL))
);

-- At most one open invitation per organization and address (a new one replaces the old one).
CREATE UNIQUE INDEX invitation_one_pending_per_email ON fleetops.invitation (organization_id, lower(email))
    WHERE status = 'pending';

ALTER TABLE fleetops.invitation ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.invitation FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.invitation
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());
-- Inside accept_invitation only: find the invitation by its token hash before the organization is known.
CREATE POLICY lookup_by_token ON fleetops.invitation FOR SELECT
    USING (token_hash = nullif(current_setting('app.invitation_token_hash', true), ''));

-- Invitations are revoked, never deleted (they are part of who-let-whom-in history until the audit log).
REVOKE DELETE ON fleetops.invitation FROM fleetops_app;

-- ---------------------------------------------------------------------------------------------
-- Accepting an invitation. Returns the organization id. Every reason a token can't be used (unknown,
-- used, revoked, expired, wrong email, suspended membership, disabled account) gives the same error,
-- SQLSTATE FO404, so the API can't leak which one it was. A verified email that already belongs to
-- another FleetOps account gives unique_violation on user_account_email_unique.
CREATE FUNCTION fleetops.accept_invitation(
    p_token_hash text, p_issuer text, p_subject text, p_verified_email text, p_display_name text)
    RETURNS uuid
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_id uuid;
    v_org uuid;
    v_email text;
    v_roles text[];
    v_status text;
    v_expires timestamptz;
    v_user uuid;
    v_user_status text;
    v_membership uuid;
    v_membership_status text;
BEGIN
    IF p_token_hash IS NULL OR p_token_hash !~ '^[0-9a-f]{64}$' OR p_issuer IS NULL OR p_subject IS NULL
            OR p_verified_email IS NULL THEN
        RAISE EXCEPTION 'invitation not valid' USING ERRCODE = 'FO404';
    END IF;

    -- 1. Find the invitation by token (the lookup_by_token policy), then lock it in its organization.
    PERFORM set_config('app.invitation_token_hash', p_token_hash, true);
    SELECT organization_id INTO v_org FROM fleetops.invitation WHERE token_hash = p_token_hash;
    PERFORM set_config('app.invitation_token_hash', '', true);
    IF v_org IS NULL THEN
        RAISE EXCEPTION 'invitation not valid' USING ERRCODE = 'FO404';
    END IF;
    PERFORM set_config('app.org_id', v_org::text, true);
    -- The row lock makes concurrent acceptances of one token wait: the second sees it already used.
    SELECT id, lower(email), roles, status, expires_at INTO v_id, v_email, v_roles, v_status, v_expires
    FROM fleetops.invitation WHERE token_hash = p_token_hash FOR UPDATE;
    IF v_status <> 'pending' OR v_expires <= now() OR v_email <> lower(btrim(p_verified_email)) THEN
        RAISE EXCEPTION 'invitation not valid' USING ERRCODE = 'FO404';
    END IF;

    -- 2. The person: found by issuer + subject only. A new identity gets a new account.
    PERFORM set_config('app.idp_issuer', p_issuer, true);
    PERFORM set_config('app.idp_subject', p_subject, true);
    SELECT e.user_id, u.status INTO v_user, v_user_status
    FROM fleetops.external_identity e JOIN fleetops.user_account u ON u.id = e.user_id;
    IF v_user IS NULL THEN
        v_user := gen_random_uuid();
        PERFORM set_config('app.user_id', v_user::text, true);
        INSERT INTO fleetops.user_account (id, email, display_name)
            VALUES (v_user, btrim(p_verified_email), left(coalesce(nullif(btrim(p_display_name), ''), split_part(p_verified_email, '@', 1)), 200));
        INSERT INTO fleetops.external_identity (issuer, subject, user_id) VALUES (p_issuer, p_subject, v_user);
    ELSIF v_user_status <> 'active' THEN
        RAISE EXCEPTION 'invitation not valid' USING ERRCODE = 'FO404';
    ELSE
        PERFORM set_config('app.user_id', v_user::text, true);
    END IF;

    -- 3. The membership: new, or a removed one brought back with exactly the invited roles. A suspended
    --    membership stays suspended (an invitation must not undo a suspension). An active member keeps
    --    their roles (an invitation never changes the roles of someone already in).
    SELECT id, status INTO v_membership, v_membership_status
    FROM fleetops.membership WHERE organization_id = v_org AND user_id = v_user FOR UPDATE;
    IF v_membership IS NULL THEN
        v_membership := gen_random_uuid();
        INSERT INTO fleetops.membership (id, organization_id, user_id) VALUES (v_membership, v_org, v_user);
        INSERT INTO fleetops.membership_role (organization_id, membership_id, role)
            SELECT v_org, v_membership, unnest(v_roles);
    ELSIF v_membership_status = 'removed' THEN
        DELETE FROM fleetops.membership_role WHERE organization_id = v_org AND membership_id = v_membership;
        UPDATE fleetops.membership SET status = 'active', updated_at = now(), version = version + 1
            WHERE organization_id = v_org AND id = v_membership;
        INSERT INTO fleetops.membership_role (organization_id, membership_id, role)
            SELECT v_org, v_membership, unnest(v_roles);
    ELSIF v_membership_status <> 'active' THEN
        RAISE EXCEPTION 'invitation not valid' USING ERRCODE = 'FO404';
    END IF;

    -- 4. Used up.
    UPDATE fleetops.invitation SET status = 'accepted', accepted_at = now(), accepted_by_user = v_user
        WHERE organization_id = v_org AND id = v_id;
    RETURN v_org;
END
$$;

REVOKE ALL ON FUNCTION fleetops.accept_invitation(text, text, text, text, text) FROM PUBLIC, fleetops_readonly;
GRANT EXECUTE ON FUNCTION fleetops.accept_invitation(text, text, text, text, text) TO fleetops_app;

-- ---------------------------------------------------------------------------------------------
-- Last-owner rule (PLT-04): an organization always keeps at least one active owner. Checked on every
-- change that could remove one: deleting or changing an owner role, or a membership with an owner role
-- leaving 'active'. Changes to one organization's owners are serialized with a transaction lock, so two
-- owners demoting each other at the same time can't leave none: the second sees the first's change.
CREATE FUNCTION fleetops.keep_an_owner()
    RETURNS trigger
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_org uuid;
    v_membership uuid;
BEGIN
    IF TG_TABLE_NAME = 'membership_role' THEN
        IF OLD.role <> 'owner' OR (TG_OP = 'UPDATE' AND NEW.role = 'owner' AND NEW.membership_id = OLD.membership_id) THEN
            RETURN coalesce(NEW, OLD);
        END IF;
        v_org := OLD.organization_id;
        v_membership := OLD.membership_id;
    ELSE
        IF TG_OP = 'UPDATE' AND (OLD.status <> 'active' OR NEW.status = 'active') THEN
            RETURN NEW;
        END IF;
        v_org := OLD.organization_id;
        v_membership := OLD.id;
        IF NOT EXISTS (SELECT 1 FROM fleetops.membership_role r
                       WHERE r.organization_id = v_org AND r.membership_id = v_membership AND r.role = 'owner') THEN
            RETURN coalesce(NEW, OLD);
        END IF;
    END IF;

    PERFORM pg_advisory_xact_lock(hashtextextended('fleetops.owners:' || v_org::text, 0));
    IF NOT EXISTS (
            SELECT 1 FROM fleetops.membership m
            JOIN fleetops.membership_role r ON r.organization_id = m.organization_id AND r.membership_id = m.id
            WHERE m.organization_id = v_org AND m.status = 'active' AND r.role = 'owner' AND m.id <> v_membership) THEN
        RAISE EXCEPTION 'an organization must keep at least one active owner'
            USING ERRCODE = 'FO409', HINT = 'Give someone else the owner role first.';
    END IF;
    RETURN coalesce(NEW, OLD);
END
$$;

REVOKE ALL ON FUNCTION fleetops.keep_an_owner() FROM PUBLIC, fleetops_app, fleetops_readonly;

CREATE TRIGGER keep_an_owner BEFORE UPDATE OR DELETE ON fleetops.membership_role
    FOR EACH ROW EXECUTE FUNCTION fleetops.keep_an_owner();
CREATE TRIGGER keep_an_owner BEFORE UPDATE OF status OR DELETE ON fleetops.membership
    FOR EACH ROW EXECUTE FUNCTION fleetops.keep_an_owner();
