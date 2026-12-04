// TEST ONLY. A local OpenID Connect provider that stands in for Auth0 in CI and local end-to-end tests
// (ADR-0005 decision 7: CI never uses a live Auth0 account). Never deployed; not part of the app.
//
// - HTTPS on TEST_OIDC_HTTPS_PORT (default 443) for the website, with issuer https://oidc.fleetops.test/.
//   The Auth0 SDK only accepts a plain hostname (no port, not "localhost"), the same "https://<domain>/" shape
//   as Auth0, so the hostname is mapped to 127.0.0.1 in /etc/hosts and the server listens on 443.
//   Certificate: TEST_OIDC_CERT / TEST_OIDC_KEY (self-signed; the website trusts it via NODE_EXTRA_CA_CERTS).
// - HTTP on TEST_OIDC_HTTP_PORT (default 4000) so the API can fetch the signing keys from /jwks in CI.
// - Access tokens: RS256, RFC 9068 (typ at+jwt), audience TEST_OIDC_AUDIENCE, 15 minutes.
// - Sign-in page: oidc-provider's development login form; the "login" typed in becomes the subject.
import { readFileSync } from "node:fs";
import http from "node:http";
import https from "node:https";
import { generateKeyPairSync } from "node:crypto";

import Provider from "oidc-provider";

const ISSUER = process.env.TEST_OIDC_ISSUER ?? "https://oidc.fleetops.test/";
const AUDIENCE = process.env.TEST_OIDC_AUDIENCE ?? "https://api.fleetops.test";
const WEB = process.env.TEST_OIDC_WEB_URL ?? "http://localhost:3000";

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
    resourceIndicators: {
      enabled: true,
      defaultResource: () => AUDIENCE,
      useGrantedResource: () => true,
      getResourceServerInfo: () => ({
        scope: "api",
        audience: AUDIENCE,
        accessTokenTTL: 900,
        accessTokenFormat: "jwt",
        jwt: { sign: { alg: "RS256" } },
      }),
    },
  },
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

const httpsPort = Number(process.env.TEST_OIDC_HTTPS_PORT ?? 443);
const httpPort = Number(process.env.TEST_OIDC_HTTP_PORT ?? 4000);
https
  .createServer({ key: readFileSync(process.env.TEST_OIDC_KEY), cert: readFileSync(process.env.TEST_OIDC_CERT) }, provider.callback())
  .listen(httpsPort, () => console.log(`[test-oidc] issuer ${ISSUER} on https port ${httpsPort}`));
http.createServer(provider.callback()).listen(httpPort, () => console.log(`[test-oidc] keys on http://localhost:${httpPort}/jwks`));
