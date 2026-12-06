-- ID-4 (#19, SEC-07): no stale authorization decisions. Founder clarification of 5 Dec 2026.
--
-- Every request of a member locks that member's membership row FOR SHARE for its whole transaction
-- (MembershipGate, CR-28) and reads the member's roles inside that transaction. This trigger makes every
-- role change (insert, update or delete in membership_role) first lock the same membership row
-- FOR NO KEY UPDATE, which conflicts with FOR SHARE. So:
--   * a role change waits until the member's in-flight transactions have finished, and
--   * every transaction that starts afterwards reads the new roles.
-- A permission check and the write it protects therefore always see the same roles. Being a trigger,
-- no code path (API, provisioning, invitations, manual SQL) can change roles without taking the lock.
CREATE FUNCTION fleetops.lock_membership_for_role_change()
    RETURNS trigger
    LANGUAGE plpgsql
    SET search_path = pg_catalog, pg_temp
    AS $$
BEGIN
    PERFORM 1 FROM fleetops.membership m
        WHERE m.organization_id = coalesce(NEW.organization_id, OLD.organization_id)
          AND m.id = coalesce(NEW.membership_id, OLD.membership_id)
        FOR NO KEY UPDATE;
    IF TG_OP = 'UPDATE' AND (NEW.organization_id, NEW.membership_id) IS DISTINCT FROM (OLD.organization_id, OLD.membership_id) THEN
        PERFORM 1 FROM fleetops.membership m
            WHERE m.organization_id = OLD.organization_id AND m.id = OLD.membership_id
            FOR NO KEY UPDATE;
    END IF;
    RETURN coalesce(NEW, OLD);
END
$$;

REVOKE ALL ON FUNCTION fleetops.lock_membership_for_role_change() FROM PUBLIC, fleetops_app, fleetops_readonly;

-- Named to run after keep_an_owner (triggers of one kind fire in name order): owner changes are first
-- serialized per organization, then the member's row is locked.
CREATE TRIGGER lock_membership_for_role_change BEFORE INSERT OR UPDATE OR DELETE ON fleetops.membership_role
    FOR EACH ROW EXECUTE FUNCTION fleetops.lock_membership_for_role_change();
