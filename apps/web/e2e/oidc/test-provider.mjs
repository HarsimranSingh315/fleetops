// TEST ONLY. A local OpenID Connect provider that stands in for Auth0 in CI and local end-to-end tests
// (ADR-0005 decision 7: CI never uses a live Auth0 account). Never deployed; not part of the app.
//
// - HTTPS on TEST_OIDC_HTTPS_PORT (default 443) and TEST_OIDC_HTTPS_HOST (default: every address) for the website,
//   with issuer https://oidc.fleetops.test/. The Auth0 SDK only accepts a plain hostname (no port, not "localhost"),
//   the same "https://<domain>/" shape as Auth0, so clients always connect to oidc.fleetops.test on port 443.
//   CI doesn't bind 443 (something on the runner sometimes holds it): it maps the hostname to its own loopback
//   address, 127.0.10.53, and a NAT rule sends 127.0.10.53:443 to this server on 127.0.0.1:9443
//   (scripts/e2e-sign-in-server.sh). Locally, the default (every address, port 443) still works.
//   Certificate: TEST_OIDC_CERT / TEST_OIDC_KEY (self-signed; the website trusts it via NODE_EXTRA_CA_CERTS).
// - HTTP on TEST_OIDC_HTTP_PORT (default 4000) so the API can fetch the signing keys from /jwks in CI.
// - Access tokens: RS256, RFC 9068 (typ at+jwt), audience TEST_OIDC_AUDIENCE, TEST_OIDC_ACCESS_TOKEN_TTL
//   seconds (default 900). CI uses 30 s, shorter than the website's 60 s refresh margin, so EVERY request
//   refreshes and rotates the refresh token: the tests then catch any stale or concurrent refresh.
// - Refresh tokens rotate on every use; reusing an old one fails and revokes the whole grant (like Auth0
//   reuse detection). Revocation endpoint enabled (sign-out revokes refresh tokens).
// - Fake Auth0 user management on the HTTP port (/oauth/token, /api/v2/...), the set-password page on
//   HTTPS (/__test/set-password) and /__test/userinfo for the API's email check (ID-3b).
// - GET /__test/events on the HTTP port only: counts of token events, so tests can prove that no stale
//   refresh token was reused and that sign-out revoked tokens.
// - POST /__test/access-token on the HTTP port only, and only when TEST_OIDC_MINT=1 (CI seeding, PB-02): an access
//   token for a synthetic subject, signed like the real ones, so a seed script can create synthetic loads, charges
//   and problems through the API's real commands (validation, idempotency, audit) instead of database inserts.
// - Sign-in page: oidc-provider's development login form; the "login" typed in becomes the subject.
import { readFileSync } from "node:fs";
import http from "node:http";
import https from "node:https";
import { createSign, generateKeyPairSync, randomUUID } from "node:crypto";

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
        // An invited person signs in with their email as the login name: that is their email, as with Auth0.
        const email = id.includes("@") ? id : `${id.replace(/[^a-z0-9]/gi, "-")}@example.test`;
        return { sub: id, email, email_verified: true, name: id };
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

// managementUsersCreated / passwordTickets (FND-17): so the rate-limit test can prove no Auth0 call was
// made once a limit was reached.
const events = { accessTokenTtl: ACCESS_TOKEN_TTL, refreshed: 0, refreshTokenReused: 0, grantRevoked: 0, refreshTokenRevoked: 0, tokenErrors: 0,
  managementUsersCreated: 0, passwordTickets: 0 };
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

// ---- Fake Auth0 user management (ID-3b, #17) --------------------------------------------------------
// Only what FleetOps uses, as verified on the real dev tenant in step 0: a client-credentials token, users
// by email, create a user, a one-time set-password ticket that also verifies the email. Plus the
// set-password page itself (HTTPS, like Auth0's) and a userinfo answer for the API's email check. The
// invited person signs in with their email as the login name, so the subject IS the email here.
const MGMT_CLIENT_ID = process.env.TEST_OIDC_MGMT_CLIENT_ID ?? "e2e-mgmt";
const MGMT_CLIENT_SECRET = process.env.TEST_OIDC_MGMT_CLIENT_SECRET ?? "e2e-mgmt-secret";
const logins = new Map(); // email -> { userId, verified, passwordSet }
const tickets = new Map(); // ticket id -> email (used once)
let ticketCount = 0;

async function readBody(req) {
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  return Buffer.concat(chunks).toString("utf8");
}

function json(res, status, body) {
  res.writeHead(status, { "content-type": "application/json" });
  res.end(JSON.stringify(body));
}

function subjectOf(req) {
  const header = req.headers.authorization ?? "";
  try {
    return JSON.parse(Buffer.from(header.replace(/^Bearer /, "").split(".")[1], "base64url").toString("utf8")).sub;
  } catch {
    return null;
  }
}

async function management(req, res, url) {
  res.on("finish", () => console.log(`[test-oidc] management ${req.method} ${url.pathname} -> ${res.statusCode}`));
  if (req.method === "POST" && url.pathname === "/oauth/token") {
    const body = JSON.parse((await readBody(req)) || "{}");
    if (body.grant_type !== "client_credentials" || body.client_id !== MGMT_CLIENT_ID || body.client_secret !== MGMT_CLIENT_SECRET) {
      return json(res, 401, { error: "access_denied" });
    }
    return json(res, 200, { access_token: "e2e-mgmt-token", expires_in: 86400, scope: "read:users create:users create:user_tickets", token_type: "Bearer" });
  }
  if (req.headers.authorization !== "Bearer e2e-mgmt-token") {
    return json(res, 401, { message: "Unauthorized" });
  }
  if (req.method === "GET" && url.pathname === "/api/v2/users-by-email") {
    const login = logins.get((url.searchParams.get("email") ?? "").toLowerCase());
    return json(res, 200, login ? [{ user_id: login.userId, email: login.email, logins_count: login.passwordSet ? 1 : 0,
      identities: [{ connection: "Username-Password-Authentication" }] }] : []);
  }
  if (req.method === "POST" && url.pathname === "/api/v2/users") {
    events.managementUsersCreated += 1;
    const body = JSON.parse(await readBody(req));
    const email = String(body.email).toLowerCase();
    logins.set(email, { userId: email, email, verified: false, passwordSet: false });
    return json(res, 201, { user_id: email, email, email_verified: false });
  }
  if (req.method === "POST" && url.pathname === "/api/v2/tickets/password-change") {
    events.passwordTickets += 1;
    const body = JSON.parse(await readBody(req));
    ticketCount += 1;
    const id = `t${ticketCount}-${Math.random().toString(36).slice(2)}`;
    tickets.set(id, String(body.user_id));
    return json(res, 201, { ticket: `${ISSUER}__test/set-password?ticket=${id}#` });
  }
  return json(res, 404, { message: "Not found" });
}

async function setPasswordPage(req, res, url) {
  const id = url.searchParams.get("ticket") ?? "";
  const email = tickets.get(id);
  if (!email) {
    res.writeHead(400, { "content-type": "text/html" });
    return res.end("<h1>This link has expired or was already used.</h1>");
  }
  if (req.method === "POST") {
    tickets.delete(id);
    const login = logins.get(email);
    if (login) Object.assign(login, { verified: true, passwordSet: true });
    res.writeHead(200, { "content-type": "text/html" });
    return res.end(`<h1>Password changed</h1><p>You can now sign in.</p><a href="${WEB}/invitations/accept">Back to FleetOps</a>`);
  }
  res.writeHead(200, { "content-type": "text/html" });
  res.end(`<h1>Change your password</h1><p>${email}</p><form method="post"><label>New password <input type="password" name="password"></label>` +
    `<button type="submit">Reset password</button></form>`);
}

const callback = provider.callback();

const httpsPort = Number(process.env.TEST_OIDC_HTTPS_PORT ?? 443);
const httpsHost = process.env.TEST_OIDC_HTTPS_HOST || undefined;
const httpPort = Number(process.env.TEST_OIDC_HTTP_PORT ?? 4000);
https
  .createServer({ key: readFileSync(process.env.TEST_OIDC_KEY), cert: readFileSync(process.env.TEST_OIDC_CERT) }, (req, res) => {
    const url = new URL(req.url, ISSUER);
    if (url.pathname === "/__test/set-password") {
      setPasswordPage(req, res, url).catch(() => json(res, 500, {}));
      return;
    }
    callback(req, res);
  })
  .listen(httpsPort, httpsHost, () =>
    console.log(`[test-oidc] issuer ${ISSUER} on https ${httpsHost ?? "*"}:${httpsPort}, access tokens ${ACCESS_TOKEN_TTL} s`));
/** RFC 9068 access token for a synthetic subject, signed with the provider's own key (test-only seeding). */
function mintAccessToken(sub) {
  const encode = (value) => Buffer.from(JSON.stringify(value)).toString("base64url");
  const now = Math.floor(Date.now() / 1000);
  const header = encode({ alg: "RS256", typ: "at+jwt", kid: signingKey.kid });
  const payload = encode({
    iss: ISSUER,
    sub,
    aud: AUDIENCE,
    iat: now,
    exp: now + 600,
    jti: randomUUID(),
    client_id: "fleetops-seed-e2e",
    scope: "api",
  });
  const signature = createSign("RSA-SHA256").update(`${header}.${payload}`).sign(privateKey).toString("base64url");
  return `${header}.${payload}.${signature}`;
}

http
  .createServer((req, res) => {
    const url = new URL(req.url, `http://localhost:${httpPort}`);
    if (url.pathname === "/__test/events") {
      return json(res, 200, events);
    }
    if (url.pathname === "/__test/access-token" && req.method === "POST" && process.env.TEST_OIDC_MINT === "1") {
      let body = "";
      req.on("data", (chunk) => (body += chunk));
      req.on("end", () => {
        let sub;
        try {
          sub = JSON.parse(body).sub;
        } catch {
          sub = undefined;
        }
        if (typeof sub !== "string" || !/^auth0\|e2e-[a-z0-9-]{1,60}$/.test(sub)) return json(res, 400, {});
        return json(res, 200, { access_token: mintAccessToken(sub) });
      });
      return;
    }
    if (url.pathname === "/__test/userinfo") {
      // Like Auth0's /userinfo for the API's email check: the invitee's subject is their email.
      const sub = subjectOf(req);
      const login = sub ? logins.get(String(sub).toLowerCase()) : undefined;
      return sub ? json(res, 200, { sub, email: login?.email ?? sub, email_verified: login?.verified === true }) : json(res, 401, {});
    }
    if (url.pathname === "/oauth/token" || url.pathname.startsWith("/api/v2/")) {
      management(req, res, url).catch(() => json(res, 500, {}));
      return;
    }
    callback(req, res);
  })
  .listen(httpPort, () => console.log(`[test-oidc] keys on http://localhost:${httpPort}/jwks`));
