#!/usr/bin/env bash
# Provisions a carrier organization and its first owner (#63; docs/engineering/operations/provisioning.md).
# Operator-only. Runs as the fleetops_operator role; there is no HTTP endpoint for this.
#
# Usage (local Docker database):
#   bash scripts/provision-organization.sh <slug> "<Organization name>" <issuer> <subject> <owner-email> "<Owner name>"
# issuer/subject: the owner's Auth0 identity (issuer https://<tenant-domain>/, subject = Auth0 "user_id").
# If that identity already has a FleetOps account, it becomes owner of the new organization too; the
# email and name are then ignored. Accounts are never matched by email. Synthetic data only until
# written authorization (AGENTS.md section 8).
set -uo pipefail

if [ "$#" -ne 6 ]; then
  echo "Usage: bash scripts/provision-organization.sh <slug> \"<Organization name>\" <issuer> <subject> <owner-email> \"<Owner name>\""
  exit 1
fi

root="$(cd "$(dirname "$0")/.." && pwd)"
if [ -n "${FLEETOPS_DB_ADMIN_PSQL:-}" ]; then
  read -r -a psql_cmd <<< "$FLEETOPS_DB_ADMIN_PSQL"
else
  psql_cmd=(docker compose -f "$root/infrastructure/local/compose.yaml" --env-file "$root/.env"
            exec -T postgres psql -U fleetops -d fleetops)
fi

if output=$("${psql_cmd[@]}" -q -t -A -v ON_ERROR_STOP=1 \
    -v slug="$1" -v name="$2" -v issuer="$3" -v subject="$4" -v email="$5" -v owner="$6" 2>&1 <<'SQL'
SET ROLE fleetops_operator;
SELECT fleetops.provision_organization(:'slug', :'name', :'issuer', :'subject', :'email', :'owner');
SQL
); then
  echo "Provisioned organization '$1': $output"
  exit 0
fi

echo "Provisioning failed. Nothing was created."
echo "$output" | grep -E "ERROR|DETAIL" | sed 's/^/  /'
reason=$(echo "$output" | grep -m1 -E "ERROR" | cut -c1-300)
"${psql_cmd[@]}" -q -v ON_ERROR_STOP=1 -v slug="$1" -v reason="$reason" >/dev/null <<'SQL' || echo "  (could not record the failure)"
SET ROLE fleetops_operator;
SELECT fleetops.record_provisioning_failure(:'slug', :'reason');
SQL
exit 1
