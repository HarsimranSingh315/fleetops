-- FND-16 follow-up (#20, review of PR #74): "sign out on every device" no longer waits for Auth0 inside a
-- database transaction. The website now:
--   1. ends the person's FleetOps sessions and records session.signed_out_everywhere (sessions ended)
--      in one transaction, and commits;
--   2. asks Auth0 to revoke the refresh tokens, with no database connection held;
--   3. records session.token_revocation_result: how many revocations Auth0 answered OK and how many
--      failed. Nothing more is claimed.
-- V202612061000 is merged and is not edited: this migration widens the action list and replaces the
-- website's function (same signature, so its grants stay: fleetops_web only).

ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_action_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_action_check CHECK (action IN (
    'invitation.created', 'invitation.revoked', 'invitation.accepted',
    'membership.roles_changed', 'membership.removed', 'membership.left',
    'organization.provisioned', 'organization.status_changed',
    'session.signed_in', 'session.signed_out', 'session.signed_out_everywhere', 'session.token_revocation_result',
    'request.refused'));

CREATE OR REPLACE FUNCTION web_session.record_session_event(p_issuer text, p_subject text, p_event text,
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
    v_details jsonb := '{}';
BEGIN
    IF p_event IS NULL OR p_event NOT IN ('session.signed_in', 'session.signed_out', 'session.signed_out_everywhere',
                                          'session.token_revocation_result') THEN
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
    IF p_event = 'session.signed_out_everywhere' THEN
        v_details := jsonb_strip_nulls(jsonb_build_object('sessions_ended', p_sessions_ended));
    ELSIF p_event = 'session.token_revocation_result' THEN
        v_details := jsonb_build_object('revocations_ok', coalesce(p_revocations_ok, 0),
                                        'revocations_failed', coalesce(p_revocations_failed, 0));
    END IF;
    PERFORM fleetops.write_audit_event(NULL, 'person', v_user, p_event, 'succeeded', NULL, NULL, v_details);
    RETURN true;
END
$$;
