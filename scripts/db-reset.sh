#!/usr/bin/env bash
# make db-reset (FND-24): deletes and recreates the LOCAL development database.
# Refuses unless FLEETOPS_DB_URL points at this machine, and asks you to type "reset".
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
url="${FLEETOPS_DB_URL:-jdbc:postgresql://localhost:5432/fleetops}"

case "$url" in
  jdbc:postgresql://localhost:*|jdbc:postgresql://localhost/*|jdbc:postgresql://127.0.0.1:*|jdbc:postgresql://127.0.0.1/*) ;;
  *)
    echo "Refusing: FLEETOPS_DB_URL is '$url', which is not this machine."
    echo "db-reset only ever touches the local Docker database."
    exit 1
    ;;
esac

if [ "${FLEETOPS_RESET_CONFIRM:-}" != "reset" ]; then
  if [ ! -t 0 ]; then
    echo "Refusing: no terminal to confirm. Set FLEETOPS_RESET_CONFIRM=reset to run without asking."
    exit 1
  fi
  echo "This deletes ALL data in the local development database (Docker volume fleetops_pgdata)."
  read -r -p 'Type "reset" to continue: ' answer
  if [ "$answer" != "reset" ]; then
    echo "Cancelled. Nothing was changed."
    exit 1
  fi
fi

compose=(docker compose -f "$root/infrastructure/local/compose.yaml" --env-file "$root/.env")
"${compose[@]}" rm --stop --force postgres
docker volume rm fleetops_pgdata >/dev/null 2>&1 || true
"${compose[@]}" up --detach --wait postgres
bash "$root/scripts/db-roles.sh"
echo "Local database recreated. The API recreates the tables (Flyway) the next time it starts."
