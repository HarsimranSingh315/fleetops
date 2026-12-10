-- WF-03 slice B (#91): proof of delivery (POD) for a delivered load. DOC-01, DOC-02, DOC-04 and DOC-05 (POD
-- only); ADR-0020. Synthetic data only (CR-26).
--
-- * Only files that passed the virus scan are recorded here: the API checks the type from the content, scans
--   the file in a quarantine folder, and only then stores it and adds this row (DOC-02). A blocked file leaves
--   no row, only an audit event (record_blocked_upload).
-- * The bytes live in the document store (a local folder now, cloud storage at hosting time), under a key made
--   of IDs only; this row is the record: type, load, version, checksum, size, who and when (DOC-04).
-- * Documents are never changed or deleted by the API. A new POD is a new version; earlier versions stay.

CREATE TABLE fleetops.document (
    id                     uuid        NOT NULL DEFAULT gen_random_uuid(),
    organization_id        uuid        NOT NULL REFERENCES fleetops.organization (id),
    load_id                uuid        NOT NULL,
    document_type          text        NOT NULL CHECK (document_type IN ('pod')),
    version                integer     NOT NULL CHECK (version >= 1),
    content_type           text        NOT NULL CHECK (content_type IN ('application/pdf', 'image/jpeg', 'image/png')),
    size_bytes             integer     NOT NULL CHECK (size_bytes BETWEEN 1 AND 20971520),
    sha256                 text        NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    -- The name the person's file had, cleaned; shown on download only. Not copied into the audit log.
    file_name              text        NOT NULL CHECK (
                               length(file_name) BETWEEN 1 AND 120
                               AND file_name !~ '[[:cntrl:]/\\]'),
    storage_key            text        NOT NULL UNIQUE CHECK (storage_key ~ '^[0-9a-f-]{36}/[0-9a-f-]{36}/[0-9a-f-]{36}$'),
    uploaded_by_membership uuid        NOT NULL,
    uploaded_at            timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (id),
    CONSTRAINT document_org_id_unique UNIQUE (organization_id, id),
    CONSTRAINT document_one_number_per_version UNIQUE (organization_id, load_id, document_type, version),
    CONSTRAINT document_load_fk FOREIGN KEY (organization_id, load_id)
        REFERENCES fleetops.freight_load (organization_id, id),
    CONSTRAINT document_uploader_fk FOREIGN KEY (organization_id, uploaded_by_membership)
        REFERENCES fleetops.membership (organization_id, id)
);

ALTER TABLE fleetops.document ENABLE ROW LEVEL SECURITY;
ALTER TABLE fleetops.document FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON fleetops.document
    USING (organization_id = fleetops.current_org_id())
    WITH CHECK (organization_id = fleetops.current_org_id());

REVOKE UPDATE, DELETE, TRUNCATE ON fleetops.document FROM fleetops_app;

CREATE TRIGGER aa_refuse_writes_unless_active BEFORE INSERT OR UPDATE OR DELETE ON fleetops.document
    FOR EACH ROW EXECUTE FUNCTION fleetops.refuse_writes_unless_active();

-- ---------------------------------------------------------------------------------------------
-- Audit (SEC-08, DOC-02): an accepted document, and a file the virus scan blocked. IDs only.
ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_action_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_action_check CHECK (action IN (
    'invitation.created', 'invitation.revoked', 'invitation.accepted',
    'membership.roles_changed', 'membership.removed', 'membership.left',
    'organization.provisioned', 'organization.status_changed',
    'session.signed_in', 'session.signed_out', 'session.signed_out_everywhere', 'session.token_revocation_result',
    'order.created', 'assignment.created', 'load.status_changed', 'stop_event.recorded',
    'document.uploaded', 'document.blocked',
    'request.refused'));
ALTER TABLE fleetops.audit_event DROP CONSTRAINT audit_event_target_type_check;
ALTER TABLE fleetops.audit_event ADD CONSTRAINT audit_event_target_type_check
    CHECK (target_type IN ('invitation', 'membership', 'organization', 'freight_order', 'load_assignment',
                           'freight_load', 'stop_event', 'document'));

CREATE FUNCTION fleetops.audit_document()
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
        'document.uploaded', 'succeeded', 'document', NEW.id, '{}');
    RETURN NULL;
END
$$;

REVOKE ALL ON FUNCTION fleetops.audit_document() FROM PUBLIC, fleetops_app, fleetops_readonly;

CREATE TRIGGER audit_document AFTER INSERT ON fleetops.document
    FOR EACH ROW EXECUTE FUNCTION fleetops.audit_document();

-- A file the virus scan blocked (DOC-02): no document row exists, so the API records it through this function,
-- for a load of the caller's own organization only. The target is the load. The outcome is "succeeded" (the
-- block happened): "refused" is kept for request.refused (V202612061000), and the action says what happened.
CREATE FUNCTION fleetops.record_blocked_upload(p_load uuid)
    RETURNS void
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
    AS $$
DECLARE
    v_org uuid := fleetops.current_org_id();
    v_actor uuid := nullif(current_setting('app.user_id', true), '')::uuid;
BEGIN
    IF v_org IS NULL OR NOT EXISTS (SELECT 1 FROM fleetops.freight_load WHERE id = p_load AND organization_id = v_org) THEN
        RAISE EXCEPTION 'no such load in this organization' USING ERRCODE = 'FO404';
    END IF;
    PERFORM fleetops.write_audit_event(v_org,
        CASE WHEN v_actor IS NULL THEN 'system' ELSE 'person' END, v_actor,
        'document.blocked', 'succeeded', 'freight_load', p_load, '{}');
END
$$;

REVOKE ALL ON FUNCTION fleetops.record_blocked_upload(uuid) FROM PUBLIC, fleetops_app, fleetops_readonly;
GRANT EXECUTE ON FUNCTION fleetops.record_blocked_upload(uuid) TO fleetops_app;
