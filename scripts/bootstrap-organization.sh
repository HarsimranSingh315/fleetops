#!/usr/bin/env bash
# Creates the FIRST organization and its owner in an environment (ID-1, identity plan 10.3).
# Operator-only: runs with the database administrator login. There is no HTTP endpoint for this.
#
# Usage (local Docker database):
#   bash scripts/bootstrap-organization.sh <slug> "<Organization name>" <owner-email> "<Owner name>" <issuer> <subject>
# The issuer and subject come from the owner's Auth0 user (dashboard: user details, "user_id" is the
# subject; the issuer is https://<your-tenant-domain>/). Use synthetic data until written authorization.
set -euo pipefail

if [ "$#" -ne 6 ]; then
  echo "Usage: bash scripts/bootstrap-organization.sh <slug> \"<Organization name>\" <owner-email> \"<Owner name>\" <issuer> <subject>"
  exit 1
fi

root="$(cd "$(dirname "$0")/.." && pwd)"
if [ -n "${FLEETOPS_DB_ADMIN_PSQL:-}" ]; then
  read -r -a psql_cmd <<< "$FLEETOPS_DB_ADMIN_PSQL"
else
  psql_cmd=(docker compose -f "$root/infrastructure/local/compose.yaml" --env-file "$root/.env"
            exec -T postgres psql -U fleetops -d fleetops)
fi

"${psql_cmd[@]}" -q -v ON_ERROR_STOP=1 \
  -v slug="$1" -v name="$2" -v email="$3" -v owner="$4" -v issuer="$5" -v subject="$6" <<'SQL'
SELECT fleetops.bootstrap_organization(:'slug', :'name', :'email', :'owner', :'issuer', :'subject') AS organization_id;
SQL
