// TEST ONLY. A local OpenID Connect provider that stands in for Auth0 in CI and local end-to-end tests
// (ADR-0005 decision 7: CI never uses a live Auth0 account). Never deployed; not part of the app.
//
// - HTTPS on TEST_OIDC_HTTPS_PORT (default 443) for the website, with issuer https://oidc.fleetops.test/.
//   The Auth0 SDK only accepts a plain hostname (no port, not "localhost"), the same "https://<domain>/" shape
//   as Auth0, so the hostname is mapped to 127.0.0.1 in /etc/hosts and the server listens on 443.
//   Certificate: TEST_OIDC_CERT / TEST_OIDC_KEY (self-signed; the website trusts it via NODE_EXTRA_CA_CERTS).
// - HTTP on TEST_OIDC_HTTP_PORT (default 4000) so the API can fetch the signing keys from /jwks in CI.
// - Access tokens: RS256, RFC 9068 (typ at+jwt), audience TEST_OIDC_AUDIENCE, TEST_OIDC_ACCESS_TOKEN_TTL
//   seconds (default 900). CI uses 30 s, shorter than the website's 60 s refresh margin, so EVERY request
//   refreshes and rotates the refresh token: the tests then catch any stale or concurrent refresh.
// - Refresh tokens rotate on every use; reusing an old one fails and revokes the whole grant (like Auth0
//   reuse detection). Revocation endpoint enabled (sign-out revokes refresh tokens).
// - GET /__test/events on the HTTP port only: counts of token events, so tests can prove that no stale
//   refresh token was reused and that sign-out revoked tokens.
// - Sign-in page: oidc-provider's development login form; the "login" typed in becomes the subject.
import { readFileSync } from "node:fs";
import http from "node:http";
import https from "node:https";
import { generateKeyPairSync } from "node:crypto";

import Provider from "oidc-provider";

const ISSUER = process.env.TEST_OIDC_ISSUER ?? "https://oidc.fleetops.test/";
const AUDIENCE = process.env.TEST_OIDC_AUDIENCE ?? "https://api.fleetops.test";
const WEB = process.env.TEST_OIDC_WEB_URL ?? "http://localhost:3000";
const ACCESS_TOKEN_TTL = Number(process.env.TEST_OIDC_ACCESS_TOKEN_TTL ?? 900);

const { privateKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });
const signingKey = { ...privateKey.export({ format: "jwk" }), kid: "e2e-key-1", alg: "RS256", use: "sig" };

const provider = new Provider(ISSUER, {
  clients: [
    {
      client_id: "fleetops-web-e2e",
      client_secret: "e2e-only-client-secret",
      redirect_uris: [`${WEB}/auth/callback`],
      post_logout_redirect_uris: [WEB],
      grant_types: ["authorization_code", "refresh_token"],
      response_types: ["code"],
      token_endpoint_auth_method: "client_secret_post",
    },
  ],
  jwks: { keys: [signingKey] },
  cookies: { keys: ["e2e-only-cookie-key"] },
  pkce: { required: () => true },
  scopes: ["openid", "profile", "email", "offline_access", "api"],
  claims: { openid: ["sub"], email: ["email", "email_verified"], profile: ["name"] },
  extraParams: ["audience"],
  features: {
    devInteractions: { enabled: true },
    rpInitiatedLogout: { enabled: true },
    revocation: { enabled: true },
    resourceIndicators: {
      enabled: true,
      defaultResource: () => AUDIENCE,
      useGrantedResource: () => true,
      getResourceServerInfo: () => ({
        scope: "api",
        audience: AUDIENCE,
        accessTokenTTL: ACCESS_TOKEN_TTL,
        accessTokenFormat: "jwt",
        jwt: { sign: { alg: "RS256" } },
      }),
    },
  },
  rotateRefreshToken: () => true,
  // Like Auth0 with offline_access: always issue a refresh token. (oidc-provider's default drops
  // offline_access unless the login prompt includes consent, which would leave refresh untested.)
  issueRefreshToken: async (_ctx, client) => client.grantTypeAllowed("refresh_token"),
  async findAccount(_ctx, id) {
    return {
      accountId: id,
      async claims() {
        return { sub: id, email: `${id.replace(/[^a-z0-9]/gi, "-")}@example.test`, email_verified: true, name: id };
      },
    };
  },
  // Treat the test client as already consented, so tests only see the sign-in form.
  async loadExistingGrant(ctx) {
    const { Grant } = ctx.oidc.provider;
    const existing = ctx.oidc.session.grantIdFor(ctx.oidc.client.clientId);
    if (existing) {
      return Grant.find(existing);
    }
    const grant = new Grant({ clientId: ctx.oidc.client.clientId, accountId: ctx.oidc.session.accountId });
    grant.addOIDCScope("openid profile email offline_access");
    grant.addResourceScope(AUDIENCE, "api");
    await grant.save();
    return grant;
  },
});
provider.on("server_error", (_ctx, error) => console.error("[test-oidc] server_error", error));

const events = { accessTokenTtl: ACCESS_TOKEN_TTL, refreshed: 0, refreshTokenReused: 0, grantRevoked: 0, refreshTokenRevoked: 0, tokenErrors: 0 };
provider.on("grant.success", (ctx) => {
  if (ctx.oidc.params?.grant_type === "refresh_token") events.refreshed += 1;
});
provider.on("grant.error", (ctx, error) => {
  events.tokenErrors += 1;
  if (ctx.oidc.params?.grant_type === "refresh_token" && error?.error === "invalid_grant") events.refreshTokenReused += 1;
  console.error("[test-oidc] token error", ctx.oidc.params?.grant_type, error?.error, error?.error_description);
});
provider.on("grant.revoked", () => (events.grantRevoked += 1));
provider.on("refresh_token.destroyed", () => (events.refreshTokenRevoked += 1));

const httpsPort = Number(process.env.TEST_OIDC_HTTPS_PORT ?? 443);
const httpPort = Number(process.env.TEST_OIDC_HTTP_PORT ?? 4000);
https
  .createServer({ key: readFileSync(process.env.TEST_OIDC_KEY), cert: readFileSync(process.env.TEST_OIDC_CERT) }, provider.callback())
  .listen(httpsPort, () => console.log(`[test-oidc] issuer ${ISSUER} on https port ${httpsPort}, access tokens ${ACCESS_TOKEN_TTL} s`));
const callback = provider.callback();
http
  .createServer((req, res) => {
    if (req.url === "/__test/events") {
      res.writeHead(200, { "content-type": "application/json" });
      res.end(JSON.stringify(events));
      return;
    }
    callback(req, res);
  })
  .listen(httpPort, () => console.log(`[test-oidc] keys on http://localhost:${httpPort}/jwks`));
