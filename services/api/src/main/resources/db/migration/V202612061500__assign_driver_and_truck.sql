-- WF-02 (#87): assign a driver and a truck to a planned load. DSP-03 (minimal drivers and trucks), DSP-04,
-- K-08, CR-14, CR-15; ADR-0019. Synthetic data only (CR-26).
--
-- * driver and truck: the organization's resources (minimal: name or unit number, active or inactive).
-- * load_assignment: the assignment lifecycle (CR-15), separate from the load's. One load, one driver, one
--   truck and a half-open window [start, end). First state 'reserved' (shown as "Assigned"); dispatching
--   and releasing come later with their own commands. At most one reserved assignment per load.
-- * resource_booking: when a driver or a truck is taken, one row per resource: the driver's and the
--   truck's rows of an assignment, and a truck's out-of-service windows. ONE exclusion constraint (K-08)
--   refuses two active rows for the same resource whose windows overlap, also when two transactions race:
--   PostgreSQL makes the second wait for the first and then refuses it (SQLSTATE 23P01). Half-open ranges,
--   so 10:00-12:00 and 12:00-14:00 touch without overlapping.
-- * Each booking row keeps a real composite foreign key to its driver or truck (SEC-03); resource_id and
--   resource_type are generated from them, so the constraint can't be fooled by a made-up id.
-- * The organization gets a time zone (founder decision on #87): dispatchers enter and read windows in it.

-- btree_gist comes from db/bootstrap/roles.sql (run by "make up", CI and the tests as the administrator).
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'btree_gist') THEN
        RAISE EXCEPTION 'The btree_gist extension is missing. Run "make up" (it creates it as the database administrator), then start the API again.';
    END IF;
END
$$;

ALTER TABLE fleetops.organization ADD COLUMN time_zone text NOT NULL DEFAULT 'America/Edmonton'
    CONSTRAINT organization_time_zone_format CHECK (time_zone ~ '^[A-Za-z]+(/[A-Za-z0-9_+-]+){1,2}$');

-- ---------------------------------------------------------------------------------------------
CREATE TABLE fleetops.driver (
    id              uuid        NOT NULL DEFAULT gen_random_uuid(),
    organization_id uuid        NOT NULL REFERENCES fleetops.organization (id),
    display_name    text        NOT NULL CHECK (
                        length(display_name) BETWEEN 1 AND 80
                        AND display_name = btrim(display_name)
                        AND display_name !~ '[[:cntrl:]]'),
    status          text        NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'inactive')),
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    version         integer     NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT driver_org_id_unique UNIQUE (organization_id, id)
);

CREATE TABLE fleetops.truck (
    id              uuid        NOT NULL DEFAULT gen_random_uuid(),
    organization_id uuid        NOT NULL REFERENCES fleetops.organization (id),
    unit_number     text        NOT NULL CHECK (
                        length(unit_number) BETWEEN 1 AND 20
                        AND unit_number = btrim(unit_number)
                        AND unit_number !~ '[[:cntrl:]]'),
    status          text        NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'inactive')),
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    version         integer     NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT truck_org_id_unique UNIQUE (organization_id, id)
);

CREATE UNIQUE INDEX truck_unit_number_unique ON fleetops.truck (organization_id, lower(unit_number));

-- A window is [start, end): both ends present, start included, end excluded, not empty, at most 14 days.
CREATE FUNCTION fleetops.is_booking_window(p_range tstzrange)
    RETURNS boolean
    LANGUAGE sql
    IMMUTABLE
    SET search_path = pg_catalog, pg_temp
    AS $$
SELECT p_range IS NOT NULL AND NOT isempty(p_range)
   AND NOT lower_inf(p_range) AND NOT upper_inf(p_range)
   AND lower_inc(p_range) AND NOT upper_inc(p_range)
   AND upper(p_range) - lower(p_range) <= interval '14 days'
$$;

CREATE TABLE fleetops.load_assignment (
    id                    uuid        NOT NULL DEFAULT gen_random_uuid(),
    organization_id       uuid        NOT NULL REFERENCES fleetops.organization (id),
    load_id               uuid        NOT NULL,
    driver_id             uuid        NOT NULL,
    truck_id              uuid        NOT NULL,
    window_range          tstzrange   NOT NULL CHECK (fleetops.is_booking_window(window_range)),
    status                text        NOT NULL DEFAULT 'reserved' CHECK (status IN ('reserved')),
    created_by_membership uuid        NOT NULL,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    version               integer     NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT load_assignment_org_id_unique UNIQUE (organization_id, id),
    CONSTRAINT load_assignment_load_fk FOREIGN KEY (organization_id, load_id)
        REFERENCES fleetops.freight_load (organization_id, id),
    CONSTRAINT load_assignment_driver_fk FOREIGN KEY (organization_id, driver_id)
        REFERENCES fleetops.driver (organization_id, id),
    CONSTRAINT load_assignment_truck_fk FOREIGN KEY (organization_id, truck_id)
        REFERENCES fleetops.truck (organization_id, id),
    CONSTRAINT load_assignment_creator_fk FOREIGN KEY (organization_id, created_by_membership)
        REFERENCES fleetops.membership (organization_id, id)
);

-- One current assignment per load (reassignment with a reason comes later, DSP-06).
CREATE UNIQUE INDEX load_assignment_one_reserved_per_load ON fleetops.load_assignment (organization_id, load_id)
    WHERE status = 'reserved';

CREATE TABLE fleetops.resource_booking (
    id              uuid        NOT NULL DEFAULT gen_random_uuid(),
    organization_id uuid        NOT NULL REFERENCES fleetops.organization (id),
    booking_type    text        NOT NULL CHECK (booking_type IN ('assignment', 'out_of_service')),
    driver_id       uuid,
    truck_id        uuid,
    resource_type   text        GENERATED ALWAYS AS (CASE WHEN driver_id IS NOT NULL THEN 'driver' ELSE 'truck' END) STORED,
    resource_id     uuid        GENERATED ALWAYS AS (coalesce(driver_id, truck_id)) STORED,
    assignment_id   uuid,
    window_range    tstzrange   NOT NULL CHECK (fleetops.is_booking_window(window_range)),
    status          text        NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'released')),
    created_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (id),
    CONSTRAINT resource_booking_org_id_unique UNIQUE (organization_id, id),
    -- Exactly one resource per row.
    CONSTRAINT resource_booking_one_resource CHECK ((driver_id IS NULL) <> (truck_id IS NULL)),
    -- An assignment's rows point at their assignment; out-of-service rows don't, and are for trucks (WF-02).
    CONSTRAINT resource_booking_kind_check CHECK (
        (booking_type = 'assignment' AND assignment_id IS NOT NULL)
        OR (booking_type = 'out_of_service' AND assignment_id IS NULL AND truck_id IS NOT NULL)),
    CONSTRAINT resource_booking_driver_fk FOREIGN KEY (organization_id, driver_id)
        REFERENCES fleetops.driver (organization_id, id),
    CONSTRAINT resource_booking_truck_fk FOREIGN KEY (organization_id, truck_id)
        REFERENCES fleetops.truck (organization_id, id),
    CONSTRAINT resource_booking_assignment_fk FOREIGN KEY (organization_id, assignment_id)
        REFERENCES fleetops.load_assignment (organization_id, id),
    -- K-08: one constraint for assignments and out-of-service windows; touching windows are allowed.
    CONSTRAINT resource_booking_no_overlap EXCLUDE USING gist (
        organization_id WITH =,
        resource_type WITH =,
        resource_id WITH =,
        window_range WITH &&
    ) WHERE (status = 'active')
);

CREATE INDEX resource_booking_assignment_idx ON fleetops.resource_booking (organization_id, assignment_id);

-- ---------------------------------------------------------------------------------------------
-- Row-level security, forced (SEC-02); read only when the organization isn't active (PLT-05); nothing is
-- deleted by the API.
ALTER TABLE fleetops.driver ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.driver FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.driver
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());

ALTER TABLE fleetops.truck ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.truck FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.truck
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());

ALTER TABLE fleetops.load_assignment ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.load_assignment FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.load_assignment
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());

ALTER TABLE fleetops.resource_booking ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.resource_booking FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.resource_booking
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());

REVOKE DELETE, TRUNCATE ON fleetops.driver, fleetops.truck, fleetops.load_assignment, fleetops.resource_booking
    FROM fleetops_app;
-- Drivers and trucks are added by the operator's seed script in WF-02; no fleet screens yet.
REVOKE INSERT, UPDATE ON fleetops.driver, fleetops.truck FROM fleetops_app;

CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.driver
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.truck
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.load_assignment
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.resource_booking
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();

-- ---------------------------------------------------------------------------------------------
-- Audit (SEC-08): "assignment.created" with IDs only, committed with the assignment.
ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_action_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_action_check CHECK (action IN (
    'invitation.created', 'invitation.revoked', 'invitation.accepted',
    'membership.roles_changed', 'membership.removed', 'membership.left',
    'organization.provisioned', 'organization.status_changed',
    'session.signed_in', 'session.signed_out', 'session.signed_out_everywhere', 'session.token_revocation_result',
    'order.created', 'assignment.created',
    'request.refused'));
ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_target_type_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_target_type_check
    CHECK (target_type IN ('invitation', 'membership', 'organization', 'freight_order', 'load_assignment'));

CREATE FUNCTION fleetops.audit_load_assignment()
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
        'assignment.created', 'succeeded', 'load_assignment', NEW.id, '{}');
    RETURN NULL;
END
$$;

REVOKE ALL ON FUNCTION fleetops.audit_load_assignment() FROM PUBLIC, fleetops_app, fleetops_readonly;

CREATE TRIGGER audit_load_assignment AFTER INSERT ON fleetops.load_assignment
    FOR EACH ROW EXECUTE FUNCTION fleetops.audit_load_assignment();
