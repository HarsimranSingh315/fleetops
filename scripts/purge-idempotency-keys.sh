#!/usr/bin/env bash
# Deletes idempotency keys older than 7 days (FND-11 #15, CR-14, ADR-0007;
# docs/engineering/operations/idempotency-keys.md). Operator-only: runs as the fleetops_operator role.
# Expired keys are already ignored by the API; this only frees space until a scheduled job exists (ADR-011).
#
# Usage (local Docker database):
#   bash scripts/purge-idempotency-keys.sh
set -uo pipefail

if [ "$#" -ne 0 ]; then
  echo "Usage: bash scripts/purge-idempotency-keys.sh"
  exit 1
fi

root="$(cd "$(dirname "$0")/.." && pwd)"
if [ -n "${FLEETOPS_DB_ADMIN_PSQL:-}" ]; then
  read -r -a psql_cmd <<< "$FLEETOPS_DB_ADMIN_PSQL"
else
  psql_cmd=(docker compose -f "$root/infrastructure/local/compose.yaml" --env-file "$root/.env"
            exec -T postgres psql -U fleetops -d fleetops)
fi

if output=$("${psql_cmd[@]}" -q -t -A -v ON_ERROR_STOP=1 2>&1 <<'SQL'
SET ROLE fleetops_operator;
SELECT fleetops.purge_idempotency_keys();
SQL
); then
  echo "Deleted $(echo "$output" | tail -n 1) expired idempotency key(s)."
  exit 0
fi

echo "Nothing was deleted."
echo "$output" | grep -E "ERROR" | sed 's/^/  /'
exit 1
