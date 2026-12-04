# Source this file (bash): exports each KEY=VALUE from .env, but only when that variable is not
# already set. A value given in the shell (e.g. FLEETOPS_DB_URL=... make db-reset) therefore wins
# over .env, the same rule Docker Compose and Spring use.
_fleetops_env_file="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/.env"
if [ -f "$_fleetops_env_file" ]; then
  while IFS= read -r _line || [ -n "$_line" ]; do
    case "$_line" in ''|'#'*) continue ;; esac
    _key="${_line%%=*}"
    _value="${_line#*=}"
    case "$_key" in *[!A-Za-z0-9_]*|'') continue ;; esac
    if [ -z "${!_key+x}" ]; then
      export "$_key=$_value"
    fi
  done < "$_fleetops_env_file"
fi
unset _fleetops_env_file _line _key _value
