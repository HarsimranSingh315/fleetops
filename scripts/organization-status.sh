#!/usr/bin/env bash
# Suspends, reactivates or closes an organization (FND-14 #18, PLT-05; docs/engineering/operations/organization-status.md).
# Operator-only: runs as the fleetops_operator role; there is no HTTP endpoint for this.
#   suspended = sign-in and read only (every write refused, leaving included)
#   active    = normal again
#   closed    = final: unreachable for everyone (export and deletion come later, PRV-05)
# Every change is recorded with the reason in fleetops.organization_status_change.
#
# Usage (local Docker database):
#   bash scripts/organization-status.sh <slug> <active|suspended|closed> "<reason>"
set -uo pipefail

if [ "$#" -ne 3 ]; then
  echo "Usage: bash scripts/organization-status.sh <slug> <active|suspended|closed> \"<reason>\""
  exit 1
fi
case "$2" in
  active|suspended|closed) ;;
  *) echo "Status must be active, suspended or closed."; exit 1 ;;
esac

root="$(cd "$(dirname "$0")/.." && pwd)"
if [ -n "${FLEETOPS_DB_ADMIN_PSQL:-}" ]; then
  read -r -a psql_cmd <<< "$FLEETOPS_DB_ADMIN_PSQL"
else
  psql_cmd=(docker compose -f "$root/infrastructure/local/compose.yaml" --env-file "$root/.env"
            exec -T postgres psql -U fleetops -d fleetops)
fi

if output=$("${psql_cmd[@]}" -q -t -A -v ON_ERROR_STOP=1 -v slug="$1" -v status="$2" -v reason="$3" 2>&1 <<'SQL'
SELECT id AS org_id FROM fleetops.organization WHERE slug = :'slug' \gset
SET ROLE fleetops_operator;
SELECT fleetops.set_organization_status(:'org_id', :'status', :'reason');
SQL
); then
  echo "Organization '$1' is now $2 (it was $(echo "$output" | tail -n 1))."
  exit 0
fi

echo "Nothing changed."
if echo "$output" | grep -q "no rows returned for"; then
  echo "  There is no organization with the slug '$1'."
fi
echo "$output" | grep -E "ERROR" | sed 's/^/  /'
exit 1
