#!/usr/bin/env bash
# make doctor (FND-24): checks the tools FleetOps needs and says how to fix what is missing.
# Exit code 0 when everything required is present, 1 otherwise. Changes nothing on your machine.
set -u

missing=0
ok()   { printf '  \033[32m✓\033[0m %s\n' "$1"; }
bad()  { printf '  \033[31m✗\033[0m %s\n      fix: %s\n' "$1" "$2"; missing=1; }
warn() { printf '  \033[33m!\033[0m %s\n      %s\n' "$1" "$2"; }

os="$(uname -s)"
echo "FleetOps prerequisites ($os $(uname -m))"

# Git
if command -v git >/dev/null 2>&1; then ok "git $(git --version | awk '{print $3}')"; else bad "git not found" "brew install git"; fi

# Java 21 (the project is built for 21; other versions may be installed alongside)
java21=""
if [ "$os" = "Darwin" ] && /usr/libexec/java_home -v 21 >/dev/null 2>&1; then
  java21="$(/usr/libexec/java_home -v 21)"
elif command -v java >/dev/null 2>&1 && java -version 2>&1 | head -1 | grep -Eq '"21[."]'; then
  java21="$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")"
elif [ -n "${JAVA_HOME:-}" ] && "$JAVA_HOME/bin/java" -version 2>&1 | head -1 | grep -Eq '"21[."]'; then
  java21="$JAVA_HOME"
fi
if [ -n "$java21" ]; then ok "Java 21 at $java21"; else bad "Java 21 not found" "brew install --cask temurin@21"; fi

# Node.js (major version from .nvmrc)
want_node="$(cat "$(dirname "$0")/../.nvmrc" 2>/dev/null || echo 24)"
if command -v node >/dev/null 2>&1; then
  have_node="$(node -v | sed 's/^v//; s/\..*//')"
  if [ "$have_node" = "$want_node" ]; then ok "Node $(node -v)"
  else warn "Node $(node -v) found; the project uses Node $want_node" "brew install fnm, then run: fnm install $want_node && fnm use $want_node"; fi
else bad "Node not found" "brew install fnm, then: fnm install $want_node"; fi
if command -v npm >/dev/null 2>&1; then ok "npm $(npm -v)"; else bad "npm not found" "comes with Node"; fi

# Docker (installed and running)
if command -v docker >/dev/null 2>&1; then
  if docker info >/dev/null 2>&1; then ok "Docker $(docker version --format '{{.Server.Version}}' 2>/dev/null) is running"
  else bad "Docker is installed but not running" "open Docker Desktop and wait until it says it is running"; fi
  if docker compose version >/dev/null 2>&1; then ok "docker compose $(docker compose version --short 2>/dev/null)"
  else bad "docker compose not found" "update Docker Desktop"; fi
else bad "Docker not found" "install Docker Desktop from docker.com"; fi

# Optional tools
if command -v gh >/dev/null 2>&1; then ok "GitHub CLI $(gh --version | head -1 | awk '{print $3}')"; else warn "GitHub CLI not found (optional)" "brew install gh"; fi

# Local settings
root="$(cd "$(dirname "$0")/.." && pwd)"
if [ -f "$root/.env" ]; then ok ".env present"; else bad ".env missing" "make env (copies .env.example; then change the password)"; fi

echo
if [ "$missing" -eq 0 ]; then echo "All required tools are ready."; else echo "Fix the items marked ✗, then run make doctor again."; fi
exit "$missing"
