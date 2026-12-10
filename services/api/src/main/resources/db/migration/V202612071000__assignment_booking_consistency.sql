-- WF-02 follow-up (#89; DSP-04, K-08, CR-15, SEC-03): an assignment and its bookings must agree, in the
-- database itself. V202612061500 is merged, so this is a new migration.
--
-- 1. A booking that belongs to an assignment has the assignment's driver or truck, and its window:
--    composite foreign keys (organization, assignment, resource, window) to the assignment. The driver key is
--    skipped for truck rows and the truck key for driver rows (MATCH SIMPLE: a NULL column skips the check),
--    and out-of-service rows have no assignment, so they skip both.
-- 2. At most one driver booking and one truck booking per assignment: a unique index.
-- 3. A reserved assignment has both, active, when the transaction commits: deferred constraint triggers on
--    both tables (SQLSTATE FO422). So the database refuses an assignment without its bookings, a booking
--    released while its assignment is still reserved, and a booking that doesn't match.

-- Existing rows must already agree; stop with a clear message if not (synthetic data only, so a
-- "make db-reset" is the way out).
DO $$
DECLARE
    v_bad integer;
BEGIN
    SELECT count(*) INTO v_bad
    FROM fleetops.load_assignment a
    WHERE a.status = 'reserved'
      AND (SELECT count(*) FROM fleetops.resource_booking b
           WHERE b.organization_id = a.organization_id AND b.assignment_id = a.id AND b.status = 'active'
             AND b.window_range = a.window_range
             AND (b.driver_id = a.driver_id OR b.truck_id = a.truck_id)) <> 2;
    IF v_bad > 0 THEN
        RAISE EXCEPTION '% assignment(s) do not match their bookings. Run "make db-reset" (synthetic data only) and start the API again.', v_bad;
    END IF;
END
$$;

ALTER TABLE fleetops.load_assignment
    ADD CONSTRAINT load_assignment_driver_window_unique UNIQUE (organization_id, id, driver_id, window_range),
    ADD CONSTRAINT load_assignment_truck_window_unique UNIQUE (organization_id, id, truck_id, window_range);

ALTER TABLE fleetops.resource_booking
    ADD CONSTRAINT resource_booking_matches_assignment_driver
        FOREIGN KEY (organization_id, assignment_id, driver_id, window_range)
        REFERENCES fleetops.load_assignment (organization_id, id, driver_id, window_range),
    ADD CONSTRAINT resource_booking_matches_assignment_truck
        FOREIGN KEY (organization_id, assignment_id, truck_id, window_range)
        REFERENCES fleetops.load_assignment (organization_id, id, truck_id, window_range);

-- One driver row and one truck row per assignment.
CREATE UNIQUE INDEX resource_booking_one_per_resource_kind ON fleetops.resource_booking (organization_id, assignment_id, resource_type)
    WHERE assignment_id IS NOT NULL;

CREATE FUNCTION fleetops.check_assignment_bookings()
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
    IF v_status IS DISTINCT FROM 'reserved' THEN
        RETURN NULL;
    END IF;
    SELECT count(*) FILTER (WHERE resource_type = 'driver'), count(*) FILTER (WHERE resource_type = 'truck')
      INTO v_driver, v_truck
      FROM fleetops.resource_booking
     WHERE assignment_id = v_assignment AND status = 'active';
    IF v_driver <> 1 OR v_truck <> 1 THEN
        RAISE EXCEPTION 'a reserved assignment needs one active driver booking and one active truck booking, with its window'
            USING ERRCODE = 'FO422';
    END IF;
    RETURN NULL;
END
$$;

-- A trigger function: nobody calls it directly (firing a trigger needs no EXECUTE right).
REVOKE ALL ON FUNCTION fleetops.check_assignment_bookings() FROM PUBLIC, fleetops_app, fleetops_readonly;

CREATE CONSTRAINT TRIGGER assignment_has_its_bookings AFTER INSERT OR UPDATE ON fleetops.load_assignment
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION fleetops.check_assignment_bookings();
CREATE CONSTRAINT TRIGGER bookings_complete_their_assignment AFTER INSERT OR UPDATE OR DELETE ON fleetops.resource_booking
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION fleetops.check_assignment_bookings();
