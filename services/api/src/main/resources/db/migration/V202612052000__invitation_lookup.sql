-- ID-3b (#17): look up an open invitation by its token, for the accept page and "Set up my login". PLT-04.
-- Returns the organization's name, the invited email and the expiry time only while the invitation is
-- pending and unexpired; otherwise no row (the caller answers "can't be used" for every case). Only the
-- API role can call it. Knowing the token is what entitles someone to see this.
CREATE FUNCTION fleetops.open_invitation(p_token_hash text)
    RETURNS TABLE (organization_name text, email text, expires_at timestamptz)
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_org uuid;
BEGIN
    IF p_token_hash IS NULL OR p_token_hash !~ '^[0-9a-f]{64}$' THEN
        RETURN;
    END IF;
    PERFORM set_config('app.invitation_token_hash', p_token_hash, true);
    SELECT i.organization_id INTO v_org FROM fleetops.invitation i
        WHERE i.token_hash = p_token_hash AND i.status = 'pending' AND i.expires_at > now();
    PERFORM set_config('app.invitation_token_hash', '', true);
    IF v_org IS NULL THEN
        RETURN;
    END IF;
    PERFORM set_config('app.org_id', v_org::text, true);
    RETURN QUERY
        SELECT o.name, i.email, i.expires_at
        FROM fleetops.invitation i JOIN fleetops.organization o ON o.id = i.organization_id
        WHERE i.token_hash = p_token_hash;
END
$$;

REVOKE ALL ON FUNCTION fleetops.open_invitation(text) FROM PUBLIC, fleetops_readonly;
GRANT EXECUTE ON FUNCTION fleetops.open_invitation(text) TO fleetops_app;
