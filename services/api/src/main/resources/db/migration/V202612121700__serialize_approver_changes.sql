-- WF-04 A3a follow-up (#122, #121; Codex review 12 Dec 2026): turning the sole-approver exception on and changing who
-- may approve must serialize even when the policy is off or has no row yet.
--
-- Before: the suspension trigger only touched an ENABLED policy row. A role change racing with "turn it on" could
-- therefore commit unseen, leaving the exception on while two people could approve (approval still re-checked the
-- count and refused, but the stored state was wrong and no suspension was recorded).
-- Now: every change that touches an approver role (or a membership's status) first makes sure the organization's
-- policy row exists and locks it, exactly as turning the exception on and approving one's own charge do. Whoever
-- takes the lock second sees the other's committed result: a role change after activation suspends it; an activation
-- after a role change counts two approvers and is refused.

CREATE OR REPLACE FUNCTION fleetops.suspend_self_approval_on_approver_change()
    RETURNS trigger
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_org uuid := coalesce(NEW.organization_id, OLD.organization_id);
    v_context text := current_setting('app.org_id', true);
BEGIN
    IF TG_TABLE_NAME = 'membership_role' THEN
        IF coalesce(NEW.role, OLD.role) <> ALL (fleetops.charge_approver_roles()) THEN
            RETURN NULL;
        END IF;
    ELSIF NEW.status = OLD.status THEN
        RETURN NULL;
    END IF;
    -- As the table owner under forced row-level security: act for exactly this organization, then restore.
    PERFORM set_config('app.org_id', v_org::text, true);
    INSERT INTO fleetops.billing_policy (organization_id) VALUES (v_org) ON CONFLICT (organization_id) DO NOTHING;
    PERFORM 1 FROM fleetops.billing_policy WHERE organization_id = v_org FOR UPDATE;
    UPDATE fleetops.billing_policy
       SET self_approval_enabled = false, suspended_at = now(), version = version + 1
     WHERE organization_id = v_org AND self_approval_enabled;
    PERFORM set_config('app.org_id', coalesce(v_context, ''), true);
    RETURN NULL;
END
$$;
