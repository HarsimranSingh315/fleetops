-- WF-01 (#81): freight order, its one load, and the load's stops. ADR-0009 (Accepted 6 Dec 2026), CR-15,
-- CR-16, CR-29. Synthetic data only (CR-26).
--
-- * An order is the customer's request; a load is the movement (CR-16). Exactly one load per order in this
--   slice: freight_load_one_per_order. Relaxing it later is dropping that constraint, plus a new ADR.
-- * Each record has its own lifecycle (CR-15). This slice has one state each: the order starts
--   'confirmed', the load 'planned' (CR-29). Later states arrive with named commands and their own
--   migration (the CHECK lists grow then).
-- * Same tenant all the way down (SEC-03): load -> order and stop -> load are composite foreign keys that
--   include organization_id, so the database refuses a stop in another organization than its load.
-- * Stop rules hold at commit (deferred constraint triggers): at least one pickup and one delivery, the
--   first stop a pickup, the last a delivery, sequences 1..n without gaps. A load with no stops can't
--   commit either. The API checks the same rules first, to give a clear answer.
-- * Orders, loads and stops are never deleted by the API (cancellation comes as a state, later).

CREATE TABLE fleetops.freight_order (
    id                    uuid        NOT NULL DEFAULT gen_random_uuid(),
    organization_id       uuid        NOT NULL REFERENCES fleetops.organization (id),
    -- The customer's or dispatcher's reference, shown on the board. Printable text, trimmed, 1-40 characters.
    reference             text        NOT NULL CHECK (
                              length(reference) BETWEEN 1 AND 40
                              AND reference = btrim(reference)
                              AND reference !~ '[[:cntrl:]]'),
    status                text        NOT NULL DEFAULT 'confirmed' CHECK (status IN ('confirmed')),
    created_by_membership uuid        NOT NULL,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    version               integer     NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT freight_order_org_id_unique UNIQUE (organization_id, id),
    CONSTRAINT freight_order_creator_fk FOREIGN KEY (organization_id, created_by_membership)
        REFERENCES fleetops.membership (organization_id, id)
);

-- One order per reference in an organization (case-insensitive), so the board's reference is unambiguous.
CREATE UNIQUE INDEX freight_order_reference_unique ON fleetops.freight_order (organization_id, lower(reference));

CREATE TABLE fleetops.freight_load (
    id              uuid        NOT NULL DEFAULT gen_random_uuid(),
    organization_id uuid        NOT NULL REFERENCES fleetops.organization (id),
    order_id        uuid        NOT NULL,
    status          text        NOT NULL DEFAULT 'planned' CHECK (status IN ('planned')),
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    version         integer     NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT freight_load_org_id_unique UNIQUE (organization_id, id),
    -- CR-16: exactly one load per order in early releases.
    CONSTRAINT freight_load_one_per_order UNIQUE (organization_id, order_id),
    CONSTRAINT freight_load_order_fk FOREIGN KEY (organization_id, order_id)
        REFERENCES fleetops.freight_order (organization_id, id)
);

CREATE INDEX freight_load_board_idx ON fleetops.freight_load (organization_id, created_at DESC);

CREATE TABLE fleetops.load_stop (
    id              uuid        NOT NULL DEFAULT gen_random_uuid(),
    organization_id uuid        NOT NULL REFERENCES fleetops.organization (id),
    load_id         uuid        NOT NULL,
    sequence        smallint    NOT NULL CHECK (sequence BETWEEN 1 AND 20),
    stop_type       text        NOT NULL CHECK (stop_type IN ('pickup', 'delivery')),
    -- A short place name, for example "Calgary yard". Addresses, windows and time zones come later (DSP-02).
    location_label  text        NOT NULL CHECK (
                        length(location_label) BETWEEN 1 AND 80
                        AND location_label = btrim(location_label)
                        AND location_label !~ '[[:cntrl:]]'),
    created_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (id),
    CONSTRAINT load_stop_org_id_unique UNIQUE (organization_id, id),
    CONSTRAINT load_stop_sequence_unique UNIQUE (organization_id, load_id, sequence),
    CONSTRAINT load_stop_load_fk FOREIGN KEY (organization_id, load_id)
        REFERENCES fleetops.freight_load (organization_id, id)
);

-- ---------------------------------------------------------------------------------------------
-- Row-level security, forced (SEC-02).
ALTER TABLE fleetops.freight_order ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.freight_order FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.freight_order
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());

ALTER TABLE fleetops.freight_load ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.freight_load FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.freight_load
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());

ALTER TABLE fleetops.load_stop ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.load_stop FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.load_stop
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());

-- Default privileges gave the API select, insert, update and delete. Nothing is deleted by the API.
REVOKE DELETE, TRUNCATE ON fleetops.freight_order, fleetops.freight_load, fleetops.load_stop FROM fleetops_app;

-- A suspended or closed organization is read only (PLT-05, V202612060900).
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.freight_order
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.freight_load
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();
CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.load_stop
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();

-- ---------------------------------------------------------------------------------------------
-- Stop rules, checked at commit for every load touched in the transaction. Runs as the caller, so it sees
-- exactly that organization's rows. SQLSTATE FO422 when the stops are not a valid route.
CREATE FUNCTION fleetops.check_load_stops()
    RETURNS trigger
    LANGUAGE plpgsql
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_load uuid;
    v_count integer;
    v_max integer;
    v_first text;
    v_last text;
    v_pickups integer;
    v_deliveries integer;
BEGIN
    IF TG_TABLE_NAME = 'freight_load' THEN
        v_load := NEW.id;
    ELSIF TG_OP = 'DELETE' THEN
        v_load := OLD.load_id;
    ELSE
        v_load := NEW.load_id;
    END IF;
    SELECT count(*), max(sequence),
           count(*) FILTER (WHERE stop_type = 'pickup'), count(*) FILTER (WHERE stop_type = 'delivery')
      INTO v_count, v_max, v_pickups, v_deliveries
      FROM fleetops.load_stop WHERE load_id = v_load;
    SELECT stop_type INTO v_first FROM fleetops.load_stop WHERE load_id = v_load ORDER BY sequence ASC LIMIT 1;
    SELECT stop_type INTO v_last FROM fleetops.load_stop WHERE load_id = v_load ORDER BY sequence DESC LIMIT 1;
    IF v_count < 2 OR v_max <> v_count OR v_pickups < 1 OR v_deliveries < 1
            OR v_first <> 'pickup' OR v_last <> 'delivery' THEN
        RAISE EXCEPTION 'a load needs stops 1..n: first a pickup, last a delivery' USING ERRCODE = 'FO422';
    END IF;
    RETURN NULL;
END
$$;

-- A trigger function: nobody calls it directly (firing a trigger needs no EXECUTE right).
REVOKE ALL ON FUNCTION fleetops.check_load_stops() FROM PUBLIC, fleetops_app, fleetops_readonly;

CREATE CONSTRAINT TRIGGER load_has_valid_stops AFTER INSERT ON fleetops.freight_load
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION fleetops.check_load_stops();
CREATE CONSTRAINT TRIGGER stops_form_a_valid_route AFTER INSERT OR UPDATE OR DELETE ON fleetops.load_stop
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION fleetops.check_load_stops();

-- ---------------------------------------------------------------------------------------------
-- Audit (SEC-08): "order.created" with IDs only, committed with the order (FND-16 rules: no free text, so
-- the reference and stop labels are not copied into the log).
ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_action_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_action_check CHECK (action IN (
    'invitation.created', 'invitation.revoked', 'invitation.accepted',
    'membership.roles_changed', 'membership.removed', 'membership.left',
    'organization.provisioned', 'organization.status_changed',
    'session.signed_in', 'session.signed_out', 'session.signed_out_everywhere', 'session.token_revocation_result',
    'order.created',
    'request.refused'));
ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_target_type_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_target_type_check
    CHECK (target_type IN ('invitation', 'membership', 'organization', 'freight_order'));

CREATE FUNCTION fleetops.audit_freight_order()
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
        'order.created', 'succeeded', 'freight_order', NEW.id, '{}');
    RETURN NULL;
END
$$;

REVOKE ALL ON FUNCTION fleetops.audit_freight_order() FROM PUBLIC, fleetops_app, fleetops_readonly;

CREATE TRIGGER audit_freight_order AFTER INSERT ON fleetops.freight_order
    FOR EACH ROW EXECUTE FUNCTION fleetops.audit_freight_order();
