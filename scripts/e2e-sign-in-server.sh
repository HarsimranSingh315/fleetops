#!/usr/bin/env bash
# Starts the TEST-ONLY sign-in server (apps/web/e2e/oidc/test-provider.mjs) for the end-to-end tests in CI.
#
# Why not simply listen on port 443: the Auth0 SDK needs the issuer https://oidc.fleetops.test/ (a plain hostname,
# so port 443), and on GitHub's runners port 443 is sometimes already taken (EADDRINUSE, e.g. run 49478916743).
# So nothing here binds 443:
#   - oidc.fleetops.test gets its own loopback address, 127.0.10.53, in /etc/hosts;
#   - the server listens on 127.0.0.1:9443 as the normal user (no sudo for node);
#   - one NAT rule sends this machine's connections to 127.0.10.53:443 to that server.
# Clients still connect to https://oidc.fleetops.test/ on 443 with the same certificate, TLS checks and issuer, so
# nothing about authentication is weakened. Whatever else holds 443 is left alone (and logged, to learn the cause).
#
# Needs: E2E_CERT (where to write the certificate the website and API trust), TEST_OIDC_ISSUER,
# TEST_OIDC_ACCESS_TOKEN_TTL. Optional: E2E_SIGN_IN_LOG (default ./oidc.log), E2E_SIGN_IN_KEY_DIR (default $RUNNER_TEMP).
set -euo pipefail

HOST=oidc.fleetops.test
ADDRESS=127.0.10.53
PORT=9443
KEY_DIR=${E2E_SIGN_IN_KEY_DIR:-${RUNNER_TEMP:-/tmp}}
LOG=${E2E_SIGN_IN_LOG:-$PWD/oidc.log}
: "${E2E_CERT:?E2E_CERT is required}"
: "${TEST_OIDC_ISSUER:?TEST_OIDC_ISSUER is required}"

if [ "$TEST_OIDC_ISSUER" != "https://$HOST/" ]; then
  echo "TEST_OIDC_ISSUER must be https://$HOST/ (got $TEST_OIDC_ISSUER)" >&2
  exit 1
fi

echo "Port 443 before starting (information only; this script never binds it):"
sudo ss -ltnp 'sport = :443' || true

# The hostname points at the dedicated loopback address only (replacing any earlier line for it).
sudo sed -i "/[[:space:]]$HOST\$/d" /etc/hosts
echo "$ADDRESS $HOST" | sudo tee -a /etc/hosts > /dev/null

openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj "/CN=$HOST" -addext "subjectAltName=DNS:$HOST" \
  -keyout "$KEY_DIR/e2e-key.pem" -out "$E2E_CERT" 2> /dev/null

# Connections from this machine to 127.0.10.53:443 go to the server on 127.0.0.1:9443. Inserted first, so no other
# NAT rule (Docker's) sees them; added only once.
if ! sudo iptables -t nat -C OUTPUT -p tcp -d "$ADDRESS" --dport 443 -j REDIRECT --to-ports "$PORT" 2> /dev/null; then
  sudo iptables -t nat -I OUTPUT 1 -p tcp -d "$ADDRESS" --dport 443 -j REDIRECT --to-ports "$PORT"
fi

TEST_OIDC_HTTPS_HOST=127.0.0.1 TEST_OIDC_HTTPS_PORT="$PORT" TEST_OIDC_KEY="$KEY_DIR/e2e-key.pem" TEST_OIDC_CERT="$E2E_CERT" \
  nohup node apps/web/e2e/oidc/test-provider.mjs > "$LOG" 2>&1 &
echo $! > "$KEY_DIR/e2e-sign-in.pid"

# Ready only when the issuer answers through the real name, port 443 and the certificate check.
for _ in $(seq 1 30); do
  if curl -sf --cacert "$E2E_CERT" "https://$HOST/.well-known/openid-configuration" > /dev/null; then
    break
  fi
  sleep 1
done
curl -sf --cacert "$E2E_CERT" "https://$HOST/.well-known/openid-configuration" | jq -e --arg issuer "$TEST_OIDC_ISSUER" '.issuer == $issuer'
echo "Sign-in server ready: $TEST_OIDC_ISSUER (via $ADDRESS:443 -> 127.0.0.1:$PORT)"
