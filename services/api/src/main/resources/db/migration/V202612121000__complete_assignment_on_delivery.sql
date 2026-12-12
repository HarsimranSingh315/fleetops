-- PR A (#95): when a load is delivered, its assignment is completed and its driver and truck are free again.
--
-- Before this, a delivered load kept an active assignment and its bookings kept the driver and truck busy until
-- the end of the planned window. Now:
--   assignment:  reserved -> active -> completed     (completed when the load becomes delivered)
--   bookings:    active -> released                  (released bookings no longer block the driver or truck)
-- completed_at is the time of the last stop event (the delivery departure), not the time it was typed in.
-- The completion happens in the database, in the same transaction as the load's change to delivered, so the
-- API can't forget it. It is audited as 'assignment.completed'.

-- 1. Statuses and the completion time.
ALTER TABLE fleetops.load_assignment DROP CONSTRAINT load_assignment_status_check;
ALTER TABLE fleetops.load_assignment
    ADD CONSTRAINT load_assignment_status_check CHECK (status IN ('reserved', 'active', 'completed')),
    ADD COLUMN completed_at timestamptz,
    ADD CONSTRAINT load_assignment_completed_check CHECK ((status = 'completed') = (completed_at IS NOT NULL));

CREATE OR REPLACE FUNCTION fleetops.check_assignment_transition()
    RETURNS trigger
    LANGUAGE plpgsql
    SET search_path = pg_catalog, pg_temp
    AS $$
BEGIN
    IF NEW.status IS DISTINCT FROM OLD.status
       AND NOT (OLD.status = 'reserved' AND NEW.status = 'active')
       AND NOT (OLD.status = 'active' AND NEW.status = 'completed') THEN
        RAISE EXCEPTION 'an assignment can''t go from % to %', OLD.status, NEW.status USING ERRCODE = 'FO409';
    END IF;
    IF NEW.completed_at IS DISTINCT FROM OLD.completed_at AND NOT (OLD.status = 'active' AND NEW.status = 'completed') THEN
        RAISE EXCEPTION 'the completion time is set once, when the assignment is completed' USING ERRCODE = 'FO409';
    END IF;
    RETURN NEW;
END
$$;

-- The transition check now also runs when only the completion time is changed.
DROP TRIGGER ab_check_assignment_transition ON fleetops.load_assignment;
CREATE TRIGGER ab_check_assignment_transition BEFORE UPDATE OF status, completed_at ON fleetops.load_assignment
    FOR EACH ROW EXECUTE FUNCTION fleetops.check_assignment_transition();

-- 2. A released booking stays released.
CREATE FUNCTION fleetops.check_booking_transition()
    RETURNS trigger
    LANGUAGE plpgsql
    SET search_path = pg_catalog, pg_temp
    AS $$
BEGIN
    IF NEW.status IS DISTINCT FROM OLD.status AND NOT (OLD.status = 'active' AND NEW.status = 'released') THEN
        RAISE EXCEPTION 'a booking can''t go from % to %', OLD.status, NEW.status USING ERRCODE = 'FO409';
    END IF;
    RETURN NEW;
END
$$;

REVOKE ALL ON FUNCTION fleetops.check_booking_transition() FROM PUBLIC, fleetops_app, fleetops_readonly;

CREATE TRIGGER ab_check_booking_transition BEFORE UPDATE OF status ON fleetops.resource_booking
    FOR EACH ROW EXECUTE FUNCTION fleetops.check_booking_transition();

-- 3. Delivered load -> completed assignment, released bookings (runs as the caller, under row-level security).
CREATE FUNCTION fleetops.complete_assignment_on_delivery()
    RETURNS trigger
    LANGUAGE plpgsql
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_assignment uuid;
    v_completed timestamptz;
BEGIN
    SELECT id INTO v_assignment FROM fleetops.load_assignment
     WHERE organization_id = NEW.organization_id AND load_id = NEW.id AND status = 'active';
    IF v_assignment IS NULL THEN
        RETURN NULL;
    END IF;
    SELECT coalesce(max(occurred_at), now()) INTO v_completed FROM fleetops.stop_event
     WHERE organization_id = NEW.organization_id AND load_id = NEW.id;
    UPDATE fleetops.resource_booking SET status = 'released'
     WHERE organization_id = NEW.organization_id AND assignment_id = v_assignment AND status = 'active';
    UPDATE fleetops.load_assignment
       SET status = 'completed', completed_at = v_completed, updated_at = now(), version = version + 1
     WHERE organization_id = NEW.organization_id AND id = v_assignment;
    RETURN NULL;
END
$$;

REVOKE ALL ON FUNCTION fleetops.complete_assignment_on_delivery() FROM PUBLIC, fleetops_app, fleetops_readonly;

CREATE TRIGGER zy_complete_assignment_on_delivery AFTER UPDATE OF status ON fleetops.freight_load
    FOR EACH ROW WHEN (NEW.status = 'delivered' AND OLD.status IS DISTINCT FROM 'delivered')
    EXECUTE FUNCTION fleetops.complete_assignment_on_delivery();

-- 4. Audit: 'assignment.completed' (IDs only).
ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_action_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_action_check CHECK (action IN (
    'invitation.created', 'invitation.revoked', 'invitation.accepted',
    'membership.roles_changed', 'membership.removed', 'membership.left',
    'organization.provisioned', 'organization.status_changed',
    'session.signed_in', 'session.signed_out', 'session.signed_out_everywhere', 'session.token_revocation_result',
    'order.created', 'assignment.created', 'assignment.completed', 'load.status_changed', 'stop_event.recorded',
    'document.uploaded', 'document.blocked',
    'request.refused'));

CREATE FUNCTION fleetops.audit_assignment_completed()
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
        'assignment.completed', 'succeeded', 'load_assignment', NEW.id, '{}');
    RETURN NULL;
END
$$;

REVOKE ALL ON FUNCTION fleetops.audit_assignment_completed() FROM PUBLIC, fleetops_app, fleetops_readonly;

CREATE TRIGGER zz_audit_assignment_completed AFTER UPDATE OF status ON fleetops.load_assignment
    FOR EACH ROW WHEN (NEW.status = 'completed' AND OLD.status IS DISTINCT FROM 'completed')
    EXECUTE FUNCTION fleetops.audit_assignment_completed();

-- 5. Loads delivered before this migration (local and test data only; no real data exists): complete them now.
--    Row-level security is lifted for the table owner for these statements only, inside this migration's
--    transaction, and forced again right after.
ALTER TABLE fleetops.freight_load NO FORCE ROW LEVEL SECURITY;
ALTER TABLE fleetops.load_assignment NO FORCE ROW LEVEL SECURITY;
ALTER TABLE fleetops.resource_booking NO FORCE ROW LEVEL SECURITY;
ALTER TABLE fleetops.stop_event NO FORCE ROW LEVEL SECURITY;
ALTER TABLE fleetops.audit_event NO FORCE ROW LEVEL SECURITY;

UPDATE fleetops.resource_booking b SET status = 'released'
  FROM fleetops.load_assignment a JOIN fleetops.freight_load l ON l.organization_id = a.organization_id AND l.id = a.load_id
 WHERE b.organization_id = a.organization_id AND b.assignment_id = a.id AND b.status = 'active'
   AND a.status = 'active' AND l.status = 'delivered';

UPDATE fleetops.load_assignment a
   SET status = 'completed', updated_at = now(), version = a.version + 1,
       completed_at = (SELECT coalesce(max(e.occurred_at), now()) FROM fleetops.stop_event e
                        WHERE e.organization_id = a.organization_id AND e.load_id = a.load_id)
  FROM fleetops.freight_load l
 WHERE l.organization_id = a.organization_id AND l.id = a.load_id AND a.status = 'active' AND l.status = 'delivered';

-- Run the deferred booking checks now (both updates are done), so the tables can be altered again.
SET CONSTRAINTS ALL IMMEDIATE;

ALTER TABLE fleetops.freight_load FORCE ROW LEVEL SECURITY;
ALTER TABLE fleetops.load_assignment FORCE ROW LEVEL SECURITY;
ALTER TABLE fleetops.resource_booking FORCE ROW LEVEL SECURITY;
ALTER TABLE fleetops.stop_event FORCE ROW LEVEL SECURITY;
ALTER TABLE fleetops.audit_event FORCE ROW LEVEL SECURITY;
