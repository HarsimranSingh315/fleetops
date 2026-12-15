# ADR-0018: Server-side web session store in PostgreSQL

- **Status:** Accepted (founder approval of ID-2, option 1, 4 Dec 2026). Pending independent review of PR for #65
- **Date:** 2026-12-04
- **Deciders:** Founder (decision); Claude (author)
- **Requirements:** PLT-03, SEC-13; ADR-004, ADR-0005, ADR-014; identity plan section 10.2

## Context

The website signs people in with Auth0 (ADR-0005). After sign-in it holds an access token and a refresh
token for each person. ADR-014 says the browser never sees these tokens, and that the website reaches
data only through the API.

The Auth0 SDK can keep the whole session (tokens included) inside an encrypted cookie. That cookie cannot
be revoked from the server: a copied cookie keeps working until it expires, and "sign out on every device"
is impossible. The founder therefore approved a server-side session store.

Options looked at:

1. **PostgreSQL, own schema, own least-privilege role** (chosen).
2. **Encrypted cookie only.** No server-side revocation; rejected.
3. **Redis.** Not allowed without a measured need and an ADR; another service to run and pay for.
4. **Store sessions through the API.** Puts refresh tokens and website session logic in the API and adds a
   second auth path to it; more moving parts for no security gain.

## Decision

1. **Narrow exception to ADR-014.** Direct database access from Next.js is permitted **exclusively for
   session management**. All business, tenant and membership data still goes through the API.
2. **Own schema and role.** Schema `web_session` (owned by `fleetops_owner`, created in `roles.sql`, table
   created by Flyway). The website connects as `fleetops_web`: `LOGIN`, `NOINHERIT`, no superuser, no
   `BYPASSRLS`, `search_path` limited to `web_session`. It has `SELECT`, `INSERT`, `UPDATE`, `DELETE` on
   `web_session.session` only, and no rights on schema `fleetops` or any provisioning function.
   `WebSessionRoleTest` proves this.
3. **Cookie.** `__fleetops_session`, `HttpOnly`, `Secure`, `SameSite=Lax`. It holds only the SDK's
   encrypted reference to a cryptographically random session ID; never tokens.
4. **At rest.** The session ID is stored only as its SHA-256 hash. Session data (tokens and claims) is
   encrypted with AES-256-GCM using `WEB_SESSION_ENCRYPTION_KEY`, a key kept in the website's environment
   (secret manager later), never in the database. The ID hash is the associated data, so a row copied onto
   another session fails to decrypt. A row that fails to decrypt counts as signed out.
5. **Lifetimes** (identity plan 10.1). Standard: idle 8 hours, absolute 7 days. Privileged (owner, admin,
   accounting, manager): idle 30 minutes, absolute 12 hours. The strictest policy wins; when the website
   cannot confirm roles it treats the person as privileged. Refreshing tokens never extends the absolute
   limit. No silent re-authentication: Auth0 is always asked with `prompt=login`.
6. **Revocation.** Sign out revokes the session's refresh token at Auth0 (SDK) and deletes the row, so a
   copied cookie stops working at once. "Sign out on every device" deletes every row for that issuer and
   subject and revokes at Auth0 the refresh token each of them held (founder decision, 4 Dec 2026:
   FleetOps sessions only; refresh tokens Auth0 gave to other applications are not touched). The logout
   redirect carries no ID token (`includeIdTokenHintInOIDCLogoutUrl: false`). Expired rows are deleted by
   `cleanupExpired()`, which also runs automatically after every 100 successful writes (new or updated).
7. **Fixation, CSRF, races.** The SDK creates a new session ID at every sign-in. The website's own state-
   changing endpoints accept only same-origin `POST` (`Origin`, or `Sec-Fetch-Site`). Concurrent requests:
   - **One refresh path.** Only `accessTokenFor()` refreshes, under a per-session lock, and it re-checks
     after getting the lock, so a waiting request uses the tokens the first one refreshed. Nothing else
     calls the SDK's `getAccessToken()`.
   - **The lock.** Requests for the same session queue in memory first; across processes, a PostgreSQL
     advisory lock held on a separate small connection pool (3), so waiters can never use up the session
     pool (5) the refresh itself needs. Waiting more than 10 s fails closed.
   - **No stale writes.** Every write to an existing session merges with the stored row under a row lock:
     the stored session remembers (as hashes) each refresh token rotated away, so a late copy (the SDK's
     rolling write, the organization switch) can never put an old refresh token back; the organization
     choice with the later `changedAt` wins; privileged stays privileged.
8. **Fail closed.** If the session database is down, the person is treated as signed out; nobody is let in
   on cached data.
9. **The API is unchanged.** It still validates every access token itself (ADR-0005); the website session
   gives no rights at the API.
10. **CI never uses a live Auth0 tenant.** A test-only OpenID Connect server (`apps/web/e2e/oidc`) runs at
    `https://oidc.fleetops.test/` on port 443, because the Auth0 SDK only accepts a plain hostname. It
    rotates refresh tokens on every use with reuse detection, and issues 30-second access tokens in CI, so
    every browser test request refreshes.
    *CI note (15 Dec 2026, #94):* clients still reach it at `https://oidc.fleetops.test/` on port 443, but in CI
    the server no longer binds 443, which is sometimes taken on GitHub's runners: the name maps to its own
    loopback address and a NAT rule forwards to the server on `127.0.0.1:9443` (`scripts/e2e-sign-in-server.sh`).
    Issuer, certificate and TLS checks are unchanged.

## Consequences

- No Redis, no new service and no paid dependency. Two new npm packages: `@auth0/nextjs-auth0` (the
  approved SDK) and `pg` (PostgreSQL driver); `oidc-provider` is a test-only dev dependency.
- Each environment needs `FLEETOPS_WEB_DB_PASSWORD` and `WEB_SESSION_ENCRYPTION_KEY`. Losing the key signs
  everyone out; it does not lose business data. Key rotation is a later task (FND-17).
- Known limits, stated so nobody over-claims them:
  - Logout is the SDK's `GET /auth/logout`. A third-party page could sign someone out; it cannot sign
    anyone in or change data.
  - Disabling a FleetOps account blocks the API at once (ID-1), but does **not** revoke Auth0 refresh
    tokens held by other systems. FleetOps does not claim that it does.
  - Auth0 back-channel logout is not available on the free plan used now; `deleteByLogoutToken` is ready
    but not wired.
  - Revoking refresh tokens is best effort, like the SDK's own logout: if Auth0 can't be reached, the
    FleetOps sessions still end and the failure is logged (never the token).
- Expired rows are deleted automatically after every 100 successful session writes, new or updated (and
  expired rows are never accepted on read). A scheduled cleanup job can be added with the first worker (ADR-011).
