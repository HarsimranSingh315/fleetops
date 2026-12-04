#!/usr/bin/env bash
# Creates the FleetOps database roles and schema, and sets their passwords (FND-07, ADR-004).
# Safe to run many times. `make up` and `make db-reset` run it for you.
#
# Needs: FLEETOPS_DB_MIGRATION_PASSWORD, FLEETOPS_DB_PASSWORD (app role), FLEETOPS_DB_READONLY_PASSWORD,
# FLEETOPS_WEB_DB_PASSWORD (website session store).
# By default it talks to the local Docker database as its administrator. To use another psql
# connection (CI), set FLEETOPS_DB_ADMIN_PSQL, e.g. "psql -h localhost -U fleetops -d fleetops".
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
sql="$root/services/api/src/main/resources/db/bootstrap/roles.sql"

missing=()
for var in FLEETOPS_DB_MIGRATION_PASSWORD FLEETOPS_DB_PASSWORD FLEETOPS_DB_READONLY_PASSWORD FLEETOPS_WEB_DB_PASSWORD; do
  [ -n "${!var:-}" ] || missing+=("$var")
done
if [ "${#missing[@]}" -gt 0 ]; then
  echo "Missing in .env: ${missing[*]}"
  echo "Your .env is missing new lines. Copy them from .env.example (see README, 'Sign-in'), or run:"
  echo "  mv .env .env.old   then   make env   then   make db-reset"
  exit 1
fi
if [ "${FLEETOPS_DB_USER:-fleetops_app}" != "fleetops_app" ]; then
  echo "FLEETOPS_DB_USER is '${FLEETOPS_DB_USER}'. The API must connect as fleetops_app (FND-07)."
  echo "Your .env may be from before FND-07. Run:  mv .env .env.old   then   make env   then   make db-reset"
  exit 1
fi

if [ -n "${FLEETOPS_DB_ADMIN_PSQL:-}" ]; then
  read -r -a psql_cmd <<< "$FLEETOPS_DB_ADMIN_PSQL"
else
  psql_cmd=(docker compose -f "$root/infrastructure/local/compose.yaml" --env-file "$root/.env"
            exec -T postgres psql -U fleetops -d fleetops)
fi

"${psql_cmd[@]}" -q -v ON_ERROR_STOP=1 < "$sql"

# psql fills :'name' from -v values and quotes them safely, so passwords never appear in the SQL.
"${psql_cmd[@]}" -q -v ON_ERROR_STOP=1 \
  -v owner_pw="$FLEETOPS_DB_MIGRATION_PASSWORD" \
  -v app_pw="$FLEETOPS_DB_PASSWORD" \
  -v readonly_pw="$FLEETOPS_DB_READONLY_PASSWORD" \
  -v web_pw="$FLEETOPS_WEB_DB_PASSWORD" <<'SQL'
ALTER ROLE fleetops_owner PASSWORD :'owner_pw';
ALTER ROLE fleetops_app PASSWORD :'app_pw';
ALTER ROLE fleetops_readonly PASSWORD :'readonly_pw';
ALTER ROLE fleetops_web PASSWORD :'web_pw';
SQL

echo "Database roles ready: fleetops_owner (migrations), fleetops_app (API), fleetops_web (website sessions), fleetops_readonly (reports)."
