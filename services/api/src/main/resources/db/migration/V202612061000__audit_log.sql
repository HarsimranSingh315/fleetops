-- FND-16 (#20), SEC-08: append-only audit log.
--
-- Founder decisions and review clarifications on #20 (5 Dec 2026):
--   * sign-ins record who and when only (no IP address, no browser);
--   * refused writes are recorded, from trusted context only: the organization is kept only when the
--     database confirms the person is a member of it;
--   * no free text: details hold only allow-listed keys with IDs, statuses, role names, counts and codes
--     (the operator's status-change reason stays in organization_status_change);
--   * a database change and its audit row commit together; events are named for what FleetOps can
--     verify (an invitation was created, not "the email arrived");
--   * only the operator reads the log until the viewer (FND-19).
--
-- The guarantee is "append-only under normal database permissions": the API, website and reporting
-- roles can't update, delete or truncate audit rows, and can't disable the trigger that refuses it,
-- because they don't own the table. A privileged database owner can still change the schema.

-- Only fixed keys, and only short ID / status / role / code / count values (no '@', no free text).
CREATE FUNCTION fleetops.audit_details_allowed(p_details jsonb)
    RETURNS boolean
    LANGUAGE sql
    IMMUTABLE
    SET search_path = pg_catalog, pg_temp
    AS $$
SELECT jsonb_typeof(p_details) = 'object'
   AND NOT EXISTS (
       SELECT 1 FROM jsonb_each(p_details) AS e(key, value)
       WHERE e.key NOT IN ('roles', 'from_roles', 'to_roles', 'from_status', 'to_status', 'status_change_id',
                           'provisioning_record_id', 'endpoint', 'code', 'sessions_ended', 'revocations_ok',
                           'revocations_failed')
          OR NOT (
                 (jsonb_typeof(e.value) = 'number' AND (e.value #>> '{}') ~ '^[0-9]{1,6}$')
              OR (jsonb_typeof(e.value) = 'string'
                  AND (e.value #>> '{}') ~ '^[A-Za-z0-9_./{}:-]{1,80}( [A-Za-z0-9_./{}:-]{1,80})?$')
              OR (jsonb_typeof(e.value) = 'array' AND jsonb_array_length(e.value) <= 12
                  AND NOT EXISTS (SELECT 1 FROM jsonb_array_elements(e.value) AS x(item)
                                  WHERE jsonb_typeof(x.item) <> 'string'
                                     OR (x.item #>> '{}') !~ '^[a-z_]{1,40}$'))
          )
   )
$$;

CREATE TABLE fleetops.audit_event (
    id              uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    occurred_at     timestamptz NOT NULL DEFAULT clock_timestamp(),
    -- Empty for person-level events (sign-in) and for refusals whose organization couldn't be verified.
    organization_id uuid        REFERENCES fleetops.organization (id),
    actor_kind      text        NOT NULL CHECK (actor_kind IN ('person', 'operator', 'system')),
    actor_user_id   uuid        REFERENCES fleetops.user_account (id),
    action          text        NOT NULL CHECK (action IN (
                        'invitation.created', 'invitation.revoked', 'invitation.accepted',
                        'membership.roles_changed', 'membership.removed', 'membership.left',
                        'organization.provisioned', 'organization.status_changed',
                        'session.signed_in', 'session.signed_out', 'session.signed_out_everywhere',
                        'request.refused')),
    outcome         text        NOT NULL CHECK (outcome IN ('succeeded', 'refused')),
    target_type     text        CHECK (target_type IN ('invitation', 'membership', 'organization')),
    target_id       uuid,
    details         jsonb       NOT NULL DEFAULT '{}' CHECK (fleetops.audit_details_allowed(details)),
    -- The API's per-request ID (FleetOps-Request-Id response header, logs), when there is one.
    request_id      uuid,
    CONSTRAINT audit_event_actor_check CHECK ((actor_kind = 'person') = (actor_user_id IS NOT NULL)),
    CONSTRAINT audit_event_target_check CHECK ((target_type IS NULL) = (target_id IS NULL)),
    CONSTRAINT audit_event_refusal_check CHECK ((outcome = 'refused') = (action = 'request.refused'))
);

CREATE INDEX audit_event_organization_idx ON fleetops.audit_event (organization_id, occurred_at);
CREATE INDEX audit_event_actor_idx ON fleetops.audit_event (actor_user_id, occurred_at);

-- Insert only. Nobody reads it through the application yet (founder decision: operator only).
REVOKE ALL ON fleetops.audit_event FROM PUBLIC, fleetops_app, fleetops_readonly, fleetops_web;
GRANT INSERT ON fleetops.audit_event TO fleetops_app;

ALTER TABLE fleetops.audit_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.audit_event FORCE ROW LEVEL SECURITY;

-- The API writes directly only the one event it builds in Java, only for the current organization and
-- person, inside the request's own transaction.
CREATE POLICY app_writes_own_events ON fleetops.audit_event FOR INSERT TO fleetops_app
    WITH CHECK (actor_kind = 'person'
                AND actor_user_id = fleetops.current_user_id()
                AND organization_id = fleetops.current_org_id()
                AND outcome = 'succeeded'
                AND action = 'membership.roles_changed');

-- Every other event is written by the functions and triggers below (they run as the owner).
CREATE POLICY written_by_audit_functions_only ON fleetops.audit_event FOR INSERT TO fleetops_owner
    WITH CHECK (current_setting('app.audit_writer', true) = 'on');

-- Append-only: no update, delete or truncate, whoever asks, while the trigger is enabled.
CREATE FUNCTION fleetops.refuse_audit_changes()
    RETURNS trigger
    LANGUAGE plpgsql
    SET search_path = pg_catalog, pg_temp
    AS $$
BEGIN
    RAISE EXCEPTION 'audit events are append-only' USING ERRCODE = 'FO405';
END
$$;

CREATE TRIGGER refuse_audit_update_delete BEFORE UPDATE OR DELETE ON fleetops.audit_event
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_audit_changes();
CREATE TRIGGER refuse_audit_truncate BEFORE TRUNCATE ON fleetops.audit_event
    FOR EACH STATEMENT EXECUTE FUNCTION fleetops.refuse_audit_changes();

-- The one place audit rows are written as the owner. Not executable by anyone else.
CREATE FUNCTION fleetops.write_audit_event(p_organization uuid, p_actor_kind text, p_actor uuid, p_action text,
                                           p_outcome text, p_target_type text, p_target uuid, p_details jsonb)
    RETURNS void
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
BEGIN
    PERFORM set_config('app.audit_writer', 'on', true);
    INSERT INTO fleetops.audit_event (organization_id, actor_kind, actor_user_id, action, outcome, target_type,
                                      target_id, details, request_id)
    VALUES (p_organization, p_actor_kind, p_actor, p_action, p_outcome, p_target_type, p_target,
            coalesce(p_details, '{}'), nullif(current_setting('app.request_id', true), '')::uuid);
    PERFORM set_config('app.audit_writer', '', true);
END
$$;
REVOKE ALL ON FUNCTION fleetops.write_audit_event(uuid, text, uuid, text, text, text, uuid, jsonb)
    FROM PUBLIC, fleetops_app, fleetops_readonly;

-- Invitations: created, revoked (also when replaced by a new one), accepted. Committed changes only.
CREATE FUNCTION fleetops.audit_invitation()
    RETURNS trigger
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_actor uuid := nullif(current_setting('app.user_id', true), '')::uuid;
BEGIN
    IF TG_OP = 'INSERT' THEN
        PERFORM fleetops.write_audit_event(NEW.organization_id, CASE WHEN v_actor IS NULL THEN 'system' ELSE 'person' END,
            v_actor, 'invitation.created', 'succeeded', 'invitation', NEW.id, jsonb_build_object('roles', to_jsonb(NEW.roles)));
    ELSIF OLD.status = 'pending' AND NEW.status = 'revoked' THEN
        PERFORM fleetops.write_audit_event(NEW.organization_id, CASE WHEN v_actor IS NULL THEN 'system' ELSE 'person' END,
            v_actor, 'invitation.revoked', 'succeeded', 'invitation', NEW.id, '{}');
    ELSIF OLD.status = 'pending' AND NEW.status = 'accepted' THEN
        PERFORM fleetops.write_audit_event(NEW.organization_id, 'person', NEW.accepted_by_user, 'invitation.accepted',
            'succeeded', 'invitation', NEW.id, jsonb_build_object('roles', to_jsonb(NEW.roles)));
    END IF;
    RETURN NULL;
END
$$;

CREATE TRIGGER zz_audit_invitation AFTER INSERT OR UPDATE OF status ON fleetops.invitation
    FOR EACH ROW EXECUTE FUNCTION fleetops.audit_invitation();

-- Members: removed by someone else, or left (the person removed themselves).
CREATE FUNCTION fleetops.audit_membership_end()
    RETURNS trigger
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_actor uuid := nullif(current_setting('app.user_id', true), '')::uuid;
BEGIN
    PERFORM fleetops.write_audit_event(NEW.organization_id, CASE WHEN v_actor IS NULL THEN 'system' ELSE 'person' END,
        v_actor, CASE WHEN v_actor = NEW.user_id THEN 'membership.left' ELSE 'membership.removed' END,
        'succeeded', 'membership', NEW.id, '{}');
    RETURN NULL;
END
$$;

CREATE TRIGGER zz_audit_membership_end AFTER UPDATE OF status ON fleetops.membership
    FOR EACH ROW WHEN (OLD.status = 'active' AND NEW.status = 'removed')
    EXECUTE FUNCTION fleetops.audit_membership_end();

-- Operator actions: the existing operator records stay; each also writes an audit event (IDs only;
-- the free-text reason stays in organization_status_change).
CREATE FUNCTION fleetops.audit_provisioning()
    RETURNS trigger
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
BEGIN
    PERFORM fleetops.write_audit_event(NEW.organization_id, 'operator', NULL, 'organization.provisioned', 'succeeded',
        'organization', NEW.organization_id, jsonb_build_object('provisioning_record_id', NEW.id::text));
    RETURN NULL;
END
$$;

CREATE TRIGGER zz_audit_provisioning AFTER INSERT ON fleetops.provisioning_record
    FOR EACH ROW WHEN (NEW.outcome = 'created') EXECUTE FUNCTION fleetops.audit_provisioning();

CREATE FUNCTION fleetops.audit_status_change()
    RETURNS trigger
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
BEGIN
    PERFORM fleetops.write_audit_event(NEW.organization_id, 'operator', NULL, 'organization.status_changed', 'succeeded',
        'organization', NEW.organization_id,
        jsonb_build_object('from_status', NEW.from_status, 'to_status', NEW.to_status, 'status_change_id', NEW.id::text));
    RETURN NULL;
END
$$;

CREATE TRIGGER zz_audit_status_change AFTER INSERT ON fleetops.organization_status_change
    FOR EACH ROW EXECUTE FUNCTION fleetops.audit_status_change();

-- The owner's default privileges give the API and reporting roles EXECUTE on new functions (FND-07):
-- take it back from every function above. Only the two entry points below are granted, each to one role.
REVOKE ALL ON FUNCTION fleetops.refuse_audit_changes(), fleetops.audit_invitation(), fleetops.audit_membership_end(),
    fleetops.audit_provisioning(), fleetops.audit_status_change()
    FROM PUBLIC, fleetops_app, fleetops_readonly;

-- Refused writes (API). The actor comes from the verified token. The organization is kept only if the
-- database confirms an active membership in it (the header alone is never trusted); otherwise it is
-- left empty. Runs in its own transaction, because the refused action itself is rolled back.
CREATE FUNCTION fleetops.record_refusal(p_actor uuid, p_organization uuid, p_endpoint text, p_code text)
    RETURNS void
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_context text := current_setting('app.org_id', true);
    v_member boolean := false;
BEGIN
    IF p_actor IS NULL THEN
        RAISE EXCEPTION 'a refusal needs the signed-in person' USING ERRCODE = 'invalid_parameter_value';
    END IF;
    IF p_organization IS NOT NULL THEN
        PERFORM set_config('app.org_id', p_organization::text, true);
        SELECT EXISTS (SELECT 1 FROM fleetops.membership m JOIN fleetops.organization o ON o.id = m.organization_id
                       WHERE m.organization_id = p_organization AND m.user_id = p_actor AND m.status = 'active'
                         AND o.status <> 'closed')
          INTO v_member;
        PERFORM set_config('app.org_id', coalesce(v_context, ''), true);
    END IF;
    PERFORM fleetops.write_audit_event(CASE WHEN v_member THEN p_organization END, 'person', p_actor,
        'request.refused', 'refused', NULL, NULL, jsonb_build_object('endpoint', p_endpoint, 'code', p_code));
END
$$;
REVOKE ALL ON FUNCTION fleetops.record_refusal(uuid, uuid, text, text) FROM PUBLIC, fleetops_app, fleetops_readonly;
GRANT EXECUTE ON FUNCTION fleetops.record_refusal(uuid, uuid, text, text) TO fleetops_app;

-- Website sessions (ID-2): signed in, signed out, signed out everywhere. The website knows only the
-- sign-in identity; this finds the FleetOps person. No FleetOps account: nothing is recorded (false).
-- Lives in web_session because the website role has no access to the fleetops schema (SEC-13).
CREATE FUNCTION web_session.record_session_event(p_issuer text, p_subject text, p_event text,
                                                 p_sessions_ended integer DEFAULT NULL,
                                                 p_revocations_ok integer DEFAULT NULL,
                                                 p_revocations_failed integer DEFAULT NULL)
    RETURNS boolean
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_issuer text := current_setting('app.idp_issuer', true);
    v_subject text := current_setting('app.idp_subject', true);
    v_user uuid;
BEGIN
    IF p_event IS NULL OR p_event NOT IN ('session.signed_in', 'session.signed_out', 'session.signed_out_everywhere') THEN
        RAISE EXCEPTION 'unknown session event' USING ERRCODE = 'invalid_parameter_value';
    END IF;
    PERFORM set_config('app.idp_issuer', coalesce(p_issuer, ''), true);
    PERFORM set_config('app.idp_subject', coalesce(p_subject, ''), true);
    SELECT user_id INTO v_user FROM fleetops.external_identity WHERE issuer = p_issuer AND subject = p_subject;
    PERFORM set_config('app.idp_issuer', coalesce(v_issuer, ''), true);
    PERFORM set_config('app.idp_subject', coalesce(v_subject, ''), true);
    IF v_user IS NULL THEN
        RETURN false;
    END IF;
    PERFORM fleetops.write_audit_event(NULL, 'person', v_user, p_event, 'succeeded', NULL, NULL,
        CASE WHEN p_event = 'session.signed_out_everywhere'
             THEN jsonb_strip_nulls(jsonb_build_object('sessions_ended', p_sessions_ended,
                                                       'revocations_ok', p_revocations_ok,
                                                       'revocations_failed', p_revocations_failed))
             ELSE '{}'::jsonb END);
    RETURN true;
END
$$;
REVOKE ALL ON FUNCTION web_session.record_session_event(text, text, text, integer, integer, integer)
    FROM PUBLIC, fleetops_app, fleetops_readonly;
GRANT EXECUTE ON FUNCTION web_session.record_session_event(text, text, text, integer, integer, integer) TO fleetops_web;
