#!/usr/bin/env bash
# Adds a few SYNTHETIC drivers and trucks, and one out-of-service window, to an organization for the WF-02
# demo (#87). Local and CI only: there are no fleet screens yet, and real driver data waits for written
# authorization (AGENTS.md section 8, CR-26). Safe to run twice: existing names and units are kept.
#
# Usage (local Docker database):
#   bash scripts/seed-synthetic-fleet.sh <organization-slug> [out-of-service-date, default tomorrow]
# Adds drivers "Synthetic Driver A/B/C", trucks S-101, S-102, S-103, and puts S-103 out of service from
# 08:00 to 12:00 on that date, in the organization's time zone.
set -euo pipefail

if [ "$#" -lt 1 ] || [ "$#" -gt 2 ]; then
  echo "Usage: bash scripts/seed-synthetic-fleet.sh <organization-slug> [out-of-service-date YYYY-MM-DD]"
  exit 1
fi
case "${FLEETOPS_ENVIRONMENT:-local}" in
  local|dev|test|ci) ;;
  *) echo "Refused: synthetic seed data is for local and CI databases only (FLEETOPS_ENVIRONMENT=${FLEETOPS_ENVIRONMENT})."; exit 1 ;;
esac
oos_date="${2:-$(date -d tomorrow +%F 2>/dev/null || date -v+1d +%F)}"
if ! [[ "$oos_date" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]]; then
  echo "The out-of-service date must look like 2027-03-02."
  exit 1
fi

root="$(cd "$(dirname "$0")/.." && pwd)"
if [ -n "${FLEETOPS_DB_ADMIN_PSQL:-}" ]; then
  read -r -a psql_cmd <<< "$FLEETOPS_DB_ADMIN_PSQL"
else
  psql_cmd=(docker compose -f "$root/infrastructure/local/compose.yaml" --env-file "$root/.env"
            exec -T postgres psql -U fleetops -d fleetops)
fi

"${psql_cmd[@]}" -q -v ON_ERROR_STOP=1 -v slug="$1" -v oos_date="$oos_date" <<'SQL'
BEGIN;
SELECT set_config('seed.slug', :'slug', true), set_config('seed.oos_date', :'oos_date', true) \g /dev/null
DO $$
DECLARE
    v_org uuid;
    v_zone text;
    v_truck uuid;
    v_day date := current_setting('seed.oos_date')::date;
    v_name text;
BEGIN
    SELECT id, time_zone INTO v_org, v_zone FROM fleetops.organization WHERE slug = current_setting('seed.slug');
    IF v_org IS NULL THEN
        RAISE EXCEPTION 'No organization with slug "%". Provision it first (scripts/provision-organization.sh).',
            current_setting('seed.slug');
    END IF;
    FOREACH v_name IN ARRAY ARRAY['Synthetic Driver A', 'Synthetic Driver B', 'Synthetic Driver C'] LOOP
        INSERT INTO fleetops.driver (organization_id, display_name)
        SELECT v_org, v_name
        WHERE NOT EXISTS (SELECT 1 FROM fleetops.driver WHERE organization_id = v_org AND display_name = v_name);
    END LOOP;
    INSERT INTO fleetops.truck (organization_id, unit_number)
    VALUES (v_org, 'S-101'), (v_org, 'S-102'), (v_org, 'S-103')
    ON CONFLICT (organization_id, lower(unit_number)) DO NOTHING;
    SELECT id INTO v_truck FROM fleetops.truck WHERE organization_id = v_org AND unit_number = 'S-103';
    INSERT INTO fleetops.resource_booking (organization_id, booking_type, truck_id, window_range)
    SELECT v_org, 'out_of_service', v_truck,
           tstzrange((v_day + time '08:00') AT TIME ZONE v_zone, (v_day + time '12:00') AT TIME ZONE v_zone, '[)')
    WHERE NOT EXISTS (
        SELECT 1 FROM fleetops.resource_booking
        WHERE organization_id = v_org AND truck_id = v_truck AND booking_type = 'out_of_service' AND status = 'active'
          AND window_range && tstzrange((v_day + time '08:00') AT TIME ZONE v_zone, (v_day + time '12:00') AT TIME ZONE v_zone, '[)'));
    RAISE NOTICE 'Synthetic fleet ready in "%": 3 drivers, trucks S-101 to S-103; S-103 out of service % 08:00-12:00 (%).',
        current_setting('seed.slug'), v_day, v_zone;
END
$$;
COMMIT;
SQL
