-- WF-03 slice A (#91): dispatch an assigned load, and record arrival and departure at each stop from the
-- office. DSP-05 (as clarified by CR-29), DSP-10 (office side), CR-14, CR-15. Synthetic data only (CR-26).
--
-- Lifecycles stay separate (CR-15):
--   load:        planned -> dispatched -> in_transit -> delivered   (named commands only)
--   assignment:  reserved -> active                                 (on dispatch)
--   stop events: arrived, departed (one of each per stop in this slice; corrections come later)
-- The database refuses any other status change, records every load status change with who and when
-- (load_transition, written only by a trigger), and audits it with IDs only.

-- ---------------------------------------------------------------------------------------------
-- Load statuses and the allowed changes.
ALTER TABLE fleetops.freight_load DROP CONSTRAINT freight_load_status_check;
ALTER TABLE fleetops.freight_load ADD CONSTRAINT freight_load_status_check
    CHECK (status IN ('planned', 'dispatched', 'in_transit', 'delivered'));

CREATE TABLE fleetops.load_transition (
    id              uuid        NOT NULL DEFAULT gen_random_uuid(),
    organization_id uuid        NOT NULL REFERENCES fleetops.organization (id),
    load_id         uuid        NOT NULL,
    from_status     text        NOT NULL,
    to_status       text        NOT NULL,
    changed_by_user uuid        REFERENCES fleetops.user_account (id),
    changed_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (id),
    CONSTRAINT load_transition_org_id_unique UNIQUE (organization_id, id),
    CONSTRAINT load_transition_load_fk FOREIGN KEY (organization_id, load_id)
        REFERENCES fleetops.freight_load (organization_id, id)
);

CREATE INDEX load_transition_load_idx ON fleetops.load_transition (organization_id, load_id, changed_at);

ALTER TABLE fleetops.load_transition ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.load_transition FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.load_transition
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());
-- Only the trigger below writes history; the API reads it.
REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON fleetops.load_transition FROM fleetops_app;
-- The trigger runs as the owner; it must still see only the row's organization through its own check.
CREATE POLICY written_by_transition_trigger ON fleetops.load_transition FOR INSERT TO fleetops_owner WITH CHECK (true);

CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.load_transition
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();

-- The transition table (DSP-05 via CR-29). Runs before the update, as the caller.
CREATE FUNCTION fleetops.check_load_transition()
    RETURNS trigger
    LANGUAGE plpgsql
    SET search_path = pg_catalog, pg_temp
    AS $$
BEGIN
    IF NEW.status IS DISTINCT FROM OLD.status AND NOT (
           (OLD.status = 'planned'    AND NEW.status = 'dispatched')
        OR (OLD.status = 'dispatched' AND NEW.status = 'in_transit')
        OR (OLD.status = 'in_transit' AND NEW.status = 'delivered')) THEN
        RAISE EXCEPTION 'a load can''t go from % to %', OLD.status, NEW.status USING ERRCODE = 'FO409';
    END IF;
    RETURN NEW;
END
$$;

REVOKE ALL ON FUNCTION fleetops.check_load_transition() FROM PUBLIC, fleetops_app, fleetops_readonly;

CREATE TRIGGER ab_check_load_transition BEFORE UPDATE OF status ON fleetops.freight_load
    FOR EACH ROW EXECUTE FUNCTION fleetops.check_load_transition();

-- History and audit for every status change, in the same transaction. SECURITY DEFINER: the API role can't
-- write history itself.
CREATE FUNCTION fleetops.record_load_transition()
    RETURNS trigger
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_actor uuid := nullif(current_setting('app.user_id', true), '')::uuid;
BEGIN
    IF NEW.status IS NOT DISTINCT FROM OLD.status THEN
        RETURN NULL;
    END IF;
    INSERT INTO fleetops.load_transition (organization_id, load_id, from_status, to_status, changed_by_user)
    VALUES (NEW.organization_id, NEW.id, OLD.status, NEW.status, v_actor);
    PERFORM fleetops.write_audit_event(NEW.organization_id,
        CASE WHEN v_actor IS NULL THEN 'system' ELSE 'person' END, v_actor,
        'load.status_changed', 'succeeded', 'freight_load', NEW.id, '{}');
    RETURN NULL;
END
$$;

REVOKE ALL ON FUNCTION fleetops.record_load_transition() FROM PUBLIC, fleetops_app, fleetops_readonly;

CREATE TRIGGER record_load_transition AFTER UPDATE OF status ON fleetops.freight_load
    FOR EACH ROW EXECUTE FUNCTION fleetops.record_load_transition();

-- ---------------------------------------------------------------------------------------------
-- Assignment: reserved -> active on dispatch. "Current" now means reserved or active.
ALTER TABLE fleetops.load_assignment DROP CONSTRAINT load_assignment_status_check;
ALTER TABLE fleetops.load_assignment ADD CONSTRAINT load_assignment_status_check CHECK (status IN ('reserved', 'active'));

DROP INDEX fleetops.load_assignment_one_reserved_per_load;
CREATE UNIQUE INDEX load_assignment_one_current_per_load ON fleetops.load_assignment (organization_id, load_id)
    WHERE status IN ('reserved', 'active');

CREATE FUNCTION fleetops.check_assignment_transition()
    RETURNS trigger
    LANGUAGE plpgsql
    SET search_path = pg_catalog, pg_temp
    AS $$
BEGIN
    IF NEW.status IS DISTINCT FROM OLD.status AND NOT (OLD.status = 'reserved' AND NEW.status = 'active') THEN
        RAISE EXCEPTION 'an assignment can''t go from % to %', OLD.status, NEW.status USING ERRCODE = 'FO409';
    END IF;
    RETURN NEW;
END
$$;

REVOKE ALL ON FUNCTION fleetops.check_assignment_transition() FROM PUBLIC, fleetops_app, fleetops_readonly;

CREATE TRIGGER ab_check_assignment_transition BEFORE UPDATE OF status ON fleetops.load_assignment
    FOR EACH ROW EXECUTE FUNCTION fleetops.check_assignment_transition();

-- The bookings check (V202612071000) now covers active assignments too.
CREATE OR REPLACE FUNCTION fleetops.check_assignment_bookings()
    RETURNS trigger
    LANGUAGE plpgsql
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_assignment uuid;
    v_status text;
    v_driver integer;
    v_truck integer;
BEGIN
    IF TG_TABLE_NAME = 'load_assignment' THEN
        v_assignment := NEW.id;
    ELSIF TG_OP = 'DELETE' THEN
        v_assignment := OLD.assignment_id;
    ELSE
        v_assignment := coalesce(NEW.assignment_id, OLD.assignment_id);
    END IF;
    IF v_assignment IS NULL THEN
        RETURN NULL; -- an out-of-service row
    END IF;
    SELECT status INTO v_status FROM fleetops.load_assignment WHERE id = v_assignment;
    IF v_status IS NULL OR v_status NOT IN ('reserved', 'active') THEN
        RETURN NULL;
    END IF;
    SELECT count(*) FILTER (WHERE resource_type = 'driver'), count(*) FILTER (WHERE resource_type = 'truck')
      INTO v_driver, v_truck
      FROM fleetops.resource_booking
     WHERE assignment_id = v_assignment AND status = 'active';
    IF v_driver <> 1 OR v_truck <> 1 THEN
        RAISE EXCEPTION 'a current assignment needs one active driver booking and one active truck booking, with its window'
            USING ERRCODE = 'FO422';
    END IF;
    RETURN NULL;
END
$$;

REVOKE ALL ON FUNCTION fleetops.check_assignment_bookings() FROM PUBLIC, fleetops_app, fleetops_readonly;

-- ---------------------------------------------------------------------------------------------
-- Stop events, entered by the office (DSP-10, office side). One arrival and one departure per stop.
ALTER TABLE fleetops.load_stop ADD CONSTRAINT load_stop_load_id_unique UNIQUE (organization_id, load_id, id);

CREATE TABLE fleetops.stop_event (
    id                     uuid        NOT NULL DEFAULT gen_random_uuid(),
    organization_id        uuid        NOT NULL REFERENCES fleetops.organization (id),
    load_id                uuid        NOT NULL,
    stop_id                uuid        NOT NULL,
    event_type             text        NOT NULL CHECK (event_type IN ('arrived', 'departed')),
    -- When it happened, as entered (UTC); when FleetOps recorded it, and who.
    occurred_at            timestamptz NOT NULL,
    recorded_at            timestamptz NOT NULL DEFAULT now(),
    recorded_by_membership uuid        NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT stop_event_org_id_unique UNIQUE (organization_id, id),
    CONSTRAINT stop_event_once_per_stop UNIQUE (organization_id, stop_id, event_type),
    -- The stop belongs to this load (and this organization).
    CONSTRAINT stop_event_stop_fk FOREIGN KEY (organization_id, load_id, stop_id)
        REFERENCES fleetops.load_stop (organization_id, load_id, id),
    CONSTRAINT stop_event_recorder_fk FOREIGN KEY (organization_id, recorded_by_membership)
        REFERENCES fleetops.membership (organization_id, id),
    CONSTRAINT stop_event_not_far_future CHECK (occurred_at <= recorded_at + interval '10 minutes')
);

CREATE INDEX stop_event_load_idx ON fleetops.stop_event (organization_id, load_id, occurred_at);

ALTER TABLE fleetops.stop_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.stop_event FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.stop_event
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());
-- Events are facts: the API adds them, never changes or deletes them (corrections come later as new events).
REVOKE UPDATE, DELETE, TRUNCATE ON fleetops.stop_event FROM fleetops_app;

CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.stop_event
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();

-- ---------------------------------------------------------------------------------------------
-- Audit (SEC-08): IDs only.
ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_action_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_action_check CHECK (action IN (
    'invitation.created', 'invitation.revoked', 'invitation.accepted',
    'membership.roles_changed', 'membership.removed', 'membership.left',
    'organization.provisioned', 'organization.status_changed',
    'session.signed_in', 'session.signed_out', 'session.signed_out_everywhere', 'session.token_revocation_result',
    'order.created', 'assignment.created', 'load.status_changed', 'stop_event.recorded',
    'request.refused'));
ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_target_type_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_target_type_check
    CHECK (target_type IN ('invitation', 'membership', 'organization', 'freight_order', 'load_assignment',
                           'freight_load', 'stop_event'));

CREATE FUNCTION fleetops.audit_stop_event()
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
        'stop_event.recorded', 'succeeded', 'stop_event', NEW.id, '{}');
    RETURN NULL;
END
$$;

REVOKE ALL ON FUNCTION fleetops.audit_stop_event() FROM PUBLIC, fleetops_app, fleetops_readonly;

CREATE TRIGGER audit_stop_event AFTER INSERT ON fleetops.stop_event
    FOR EACH ROW EXECUTE FUNCTION fleetops.audit_stop_event();
