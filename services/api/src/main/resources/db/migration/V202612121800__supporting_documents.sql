-- Supporting documents (#138; DOC-01, DOC-02, DOC-04, DOC-05; ADR-0020): besides the POD, a load can hold a bill of
-- lading, a rate confirmation, lumper receipts, scale tickets and other receipts. They go through the same pipeline
-- (quarantine, virus scan before storing, type from content, 20 MB, idempotent, audited); only files that passed the
-- scan ever get a row. The type codes are the same as the customer's required documents (customer.required_documents).
-- For a POD, a new version replaces the earlier one for display; for receipts, each version is its own receipt and
-- none replaces another. Nothing is ever changed or deleted. Synthetic data only (CR-26).
ALTER TABLE fleetops.document DROP CONSTRAINT document_document_type_check;
ALTER TABLE fleetops.document ADD CONSTRAINT document_document_type_check
    CHECK (document_type IN ('pod', 'bol', 'rate_confirmation', 'lumper_receipt', 'scale_ticket', 'other_receipt'));
