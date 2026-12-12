-- A3a (#122). History and audit are still written only by triggers.
-- Grant only the columns needed by the six versioned commands.
GRANT INSERT (organization_id, load_id, order_id, terms_version, charge_type,
              quantity, unit_amount, currency, taxable, description, stop_id, period_start, period_end,
              external_reference, evidence_id, revises_charge_id, proposed_by, changed_by, reason)
    ON fleetops.charge TO fleetops_app;
GRANT UPDATE (terms_version, charge_type, quantity, unit_amount, currency, taxable, description,
              stop_id, period_start, period_end, external_reference, evidence_id, changed_by,
              reason, version, status)
    ON fleetops.charge TO fleetops_app;
