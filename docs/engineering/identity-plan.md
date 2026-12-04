# Identity implementation plan (F-03, ADR-0005)

Status: **approved with conditions by the founder, 4 Dec 2026** (issue #58). ID-1 (#60) is authorized
after this document merges; each later increment needs its own approval. Facts about Auth0 were checked
on 4 Dec 2026 and are marked *verified* (with source) or *to confirm*.

## 1. How it fits together

```mermaid
flowchart LR
  B[Browser] -- "HttpOnly session cookie only" --> W[Next.js server\n@auth0/nextjs-auth0]
  W -- "OIDC: Authorization Code + PKCE" --> A[Auth0 Universal Login]
  W -- "Bearer access token\n+ selected organization" --> API[Spring API\nOAuth2 resource server]
  API -- "JWKS (cached)" --> A
  API -- "tenant per transaction\n(SET LOCAL, FND-09)" --> DB[(PostgreSQL\nRLS forced)]
```

| Concern | Owner |
| --- | --- |
| Passwords, reset, MFA, brute-force protection | Auth0 |
| Who the person is (`iss` + `sub`) | Auth0 token, mapped to our `user_account.id` |
| Organizations, memberships, roles, permissions, account status | PostgreSQL (FleetOps) |
| Tenant isolation | API membership check **and** RLS (independent) |

## 2. Sequences

### 2.1 Sign-in

```mermaid
sequenceDiagram
  actor U as Person
  participant W as Next.js server
  participant A as Auth0
  participant API as FleetOps API
  U->>W: open app (no session)
  W->>A: redirect /authorize (code + PKCE, audience = FleetOps API)
  U->>A: email + password (+ MFA when required)
  A->>W: /auth/callback?code
  W->>A: exchange code + PKCE verifier
  A-->>W: ID token, access token (≤ 15 min), refresh token
  W->>W: encrypted HttpOnly session cookie (tokens stay server-side)
  W->>API: GET /api/v1/me (Bearer access token)
  API->>API: validate signature, iss, aud, exp, nbf, typ
  API->>API: map iss+sub → user_account (refuse unknown or disabled)
  API-->>W: person + active memberships
  W-->>U: pick organization (or the only one)
```

### 2.2 Every API request (tenant context)

```mermaid
sequenceDiagram
  participant W as Next.js server
  participant API as FleetOps API
  participant DB as PostgreSQL
  W->>API: request + Bearer token + FleetOps-Organization: <uuid from session> (untrusted)
  API->>API: validate token (fail → 401 problem)
  API->>DB: map iss+sub → user (RLS: only that identity row); account active?
  API->>DB: MembershipGate: active membership in that organization, organization not closed? (RLS: that org only)
  alt disabled account / not a member / suspended / removed / unknown or closed org
    API-->>W: 404 problem (reveals nothing)
  else member
    API->>API: role check for this operation (deny by default, SEC-07)
    API->>DB: each transaction: SET LOCAL app.org_id, then re-check membership FOR SHARE, then work
    API-->>W: result
  end
```

### 2.3 Switching organization (PLT-02)

```mermaid
sequenceDiagram
  actor U as Person
  participant W as Next.js server
  participant API as FleetOps API
  U->>W: switch to organization X
  W->>API: POST /api/v1/session/organization {X}
  API->>API: MembershipGate(user, X) — re-checked, never cached
  API->>API: audit "organization switched" (SEC-08)
  API-->>W: ok
  W->>W: store X in session; next requests use X
```

### 2.4 Invitation and first sign-in (FND-13; no self-registration)

```mermaid
sequenceDiagram
  actor Admin
  actor N as New person
  participant W as Next.js server
  participant A as Auth0
  participant API as FleetOps API
  Admin->>API: invite email + roles (needs admin/owner)
  API->>API: store hash of single-use token, expires in 7 days
  API-->>N: email link (Mailpit locally)
  N->>W: open link
  W->>A: sign-up/sign-in through Universal Login (Auth0 user created by invitation flow)
  W->>API: accept invitation (token + access token)
  API->>API: token valid, unused, not expired, email matches → link iss+sub to user, create membership
  API->>API: mark invitation used (a second use fails)
```

Because public sign-up is disabled in Auth0, the invited person's Auth0 account is created through the
Auth0 Management API at invitation time (password set by the person via Auth0's own email). The exact
Auth0 mechanism is confirmed in ID-3 before building.

### 2.5 Revocation

```mermaid
sequenceDiagram
  actor Admin
  participant API as FleetOps API
  participant DB as PostgreSQL
  Admin->>API: suspend/remove membership, or disable account
  API->>DB: membership.status / user_account.status updated
  Note over API,DB: the very next request fails the membership or account check (immediate)
  Note over API: tokens already issued expire in ≤ 15 min (PLT-03); refresh is refused for disabled accounts
```

## 3. Increments (each one issue, one pull request, CI green, founder merge)

| # | Increment | Requirements | Depends on | Main tests |
| --- | --- | --- | --- | --- |
| ID-1 (#60) | **API resource server and identity mapping:** token validation, `external_identity` table (RLS by transaction-local issuer + subject), `user_account.status`, `membership` status `suspended`, organization lifecycle check, membership re-check inside every business transaction, deny-by-default security, `/api/v1/me`, untrusted organization header, production configuration guard, operator bootstrap script, 401/404 problem details | PLT-03, SEC-01 + CR-28, SEC-02, SEC-07 (deny by default) | #56, #57 (merged), this plan | valid token; missing, expired, not-yet-valid, tampered, wrong issuer, wrong audience, ID token, non-RS256; unknown identity; disabled account; suspended and removed membership; closed organization; another organization's header on a direct API call; nested switch; concurrent revocation; JWKS unreachable → 401; external-identity pool leak; production guard |
| ID-2 | **Web sign-in:** `@auth0/nextjs-auth0`, session cookie, `/me`, organization picker and switch (audited later), logout, CSRF on state-changing routes | PLT-02, PLT-03, ADR-014 | ID-1; founder's dev tenant (section 6) | session cookie flags; no token in browser storage; logout clears session; switch re-checks membership; Playwright against a local test OIDC provider (no live Auth0 in CI) |
| ID-3 | **Invitations (FND-13):** 7-day single-use invites, last-owner rule, no self-registration | PLT-04 | ID-1, ID-2 | expired and reused invitation fail; email mismatch fails; last owner can't be removed |
| ID-4 | **Permission matrix (FND-15):** deny by default, one test per endpoint per role; FND-10 cross-tenant framework fails the build for an endpoint without tests | SEC-06, SEC-07 | ID-1 | unauthorized roles; privilege escalation (a member can't grant a role above their own, can't edit own roles); cross-tenant on every endpoint |
| ID-5 | **MFA for privileged roles:** API requires the MFA authentication method for owner, admin, accounting, manager; step-up login from the web app | PLT-03, SEC-13 | ID-2; **paid plan approved** | privileged member without MFA → 403 `mfa_required`; with MFA → allowed |
| ID-6 | **Live smoke test:** manual GitHub workflow that signs in to the dev Auth0 tenant (never on pull requests) | — | ID-2 | real login works end to end |

Session lengths are approved; see section 10.

## 4. Your acceptance tests → where they live

| Founder's test | Increment |
| --- | --- |
| Valid authentication | ID-1 (API), ID-2 (web) |
| Missing, expired and tampered tokens | ID-1 |
| Incorrect issuer and audience (and ID token used as access token) | ID-1 |
| Unauthorized roles | ID-4 |
| Cross-tenant access attempts | ID-1, ID-4 (every endpoint) |
| Suspended memberships | ID-1 |
| Revoked access (removed member, disabled account) | ID-1 |
| Organization switching | ID-2 |
| Expired and reused invitations | ID-3 |
| Privilege escalation | ID-4 |
| Identity-provider outage | ID-1 (JWKS unreachable → 401, no fail-open), ID-2 (login page error) |
| Database connection-pool tenant isolation | Done in FND-09 (#57) |
| Session security and logout | ID-2 |

## 5. Threat model (STRIDE)

| Threat | Example | Control | Test |
| --- | --- | --- | --- |
| Spoofing | Forged or `alg: none` token | Signature via Auth0 JWKS (RS256 only), `iss`, `aud`, `exp`, `nbf`, `typ` checks | ID-1 tampered / wrong-issuer tests |
| Spoofing | ID token sent as access token | Audience must be the FleetOps API; RFC 9068 `at+jwt` type required | ID-1 |
| Spoofing | Client claims another organization | Membership checked every request; RLS refuses other rows anyway | ID-1, FND-08/09 tests |
| Tampering | Roles or org in token claims edited | Claims ignored; roles read from PostgreSQL only | ID-4 |
| Repudiation | "I didn't switch / grant that" | Audit log of sign-in, switch, role change (SEC-08, FND-16) | FND-16 |
| Information disclosure | Token stolen from browser | Tokens only on the server; cookie `HttpOnly`, `Secure`, `SameSite=Lax`; CSP (FND-17) | ID-2 |
| Information disclosure | Probing other tenants' IDs | 404 for not-found and not-allowed alike | ID-1, ID-4 |
| Information disclosure | Tokens or emails in logs | Never log tokens; structured logs with user UUID, not email | code review + log test in ID-1 |
| Denial of service | Credential stuffing | Auth0 attack protection (brute force, suspicious IP); MFA for privileged roles | ID-5, FND-17 |
| Denial of service | Auth0 outage | Fail closed (401); cached keys keep valid tokens working until expiry; clear sign-in error | ID-1, ID-2 |
| Elevation of privilege | Member grants self owner | Only owner/admin manage roles; nobody edits own roles; last-owner rule | ID-3, ID-4 |
| Elevation of privilege | Removed member keeps access | Membership + account status checked every request; 15-min tokens | ID-1 |
| Elevation of privilege | CSRF on state change | SameSite cookie + Origin check / CSRF token on web routes; API accepts only bearer tokens from the server | ID-2 |
| Misconfiguration | Test keys or dev tenant in production | No test login path in code; per-environment issuer and audience; startup fails if they are missing or not `https` | ID-1 |

## 6. Auth0 dashboard steps for the founder (development tenant only)

Do these yourself; **never paste the client secret into a chat, an issue or a pull request.**

1. Sign up at auth0.com (Free plan). Create a tenant named `fleetops-dev`. **Region: choose Canada if
   it is offered** (Auth0's documentation lists Canada among public-cloud regions — *to confirm* on
   screen); otherwise United States. Mark the environment as **Development**.
2. **Applications → APIs → Create API.** Name `FleetOps API (dev)`. Identifier
   `https://api.dev.fleetops.local` (this is the audience; it does not need to exist). Signing algorithm
   **RS256**. In Settings: **Token Expiration 900** seconds; **JSON Web Token (JWT) Profile: RFC 9068**;
   **Allow Offline Access: on** (for refresh tokens).
3. **Applications → Applications → Create Application.** Name `FleetOps Web (dev)`, type **Regular Web
   Application**. In Settings:
   - Allowed Callback URLs: `http://localhost:3000/auth/callback`
   - Allowed Logout URLs: `http://localhost:3000`
   - Allowed Web Origins: `http://localhost:3000`
   - Refresh Token Rotation: **on**. Advanced → Grant Types: only **Authorization Code** and **Refresh Token**.
4. **Authentication → Database → Username-Password-Authentication:** turn **Disable Sign Ups on**.
   Password policy **Good** or stronger, minimum length 12. In the application's **Connections** tab,
   enable only this database (no social logins for now).
5. **Security → Attack Protection:** turn on **Brute-force Protection** and **Suspicious IP Throttling**;
   turn on **Breached Password Detection** if your plan offers it.
6. **User Management → Users → Create User:** one account for yourself, to test sign-in.
7. Put these in your Mac's `.env` only (the file is ignored by Git):
   `AUTH0_DOMAIN`, `AUTH0_CLIENT_ID`, `AUTH0_CLIENT_SECRET`, `AUTH0_AUDIENCE` (the identifier from
   step 2), `AUTH0_SECRET` (generate with `openssl rand -hex 32`), `APP_BASE_URL=http://localhost:3000`.
   ID-2 adds them to `.env.example` with fake values.
8. Tell Claude only the **domain** and the **audience** (they are not secret). Staging and production
   tenants come later, created the same way with their own URLs.

MFA (Security → Multi-factor Auth) is not available on the Free plan; it is switched on in ID-5 after
the plan decision below.

## 7. Cost and vendor review

| Item | Finding | Status |
| --- | --- | --- |
| Free plan | $0 up to 25,000 monthly active users; **no MFA factors** | Verified ([Auth0 pricing](https://auth0.com/pricing), 4 Dec 2026) |
| Essentials | From $35/month at 500 MAU on the default (B2C) tab, includes Pro MFA; B2B tab from $150/month at 500 MAU | $35 verified on the pricing page; $150 B2B from independent guides (Nov 2026), *to confirm* |
| Professional | From $240/month at 500 MAU (B2C); B2B from $800/month | $240 verified; $800 *to confirm* |
| Larger tiers | Independent guides (Nov 2026): B2C Essentials about $700/month at 10,000 MAU; B2B Essentials about $2,100 at 10,000 and $3,800 at 20,000 | *to confirm* on the pricing slider or with Auth0 sales |
| Startup program | One year of B2B Professional free, up to 100,000 MAU; requires **venture-backed with under $5M funding**, under $1M ARR, under 2 years since incorporation | Verified ([Auth0 for Startups](https://auth0.com/startups/vip)). FleetOps is not venture-backed today, so it likely does **not** qualify; ask Auth0 |
| B2C vs B2B plan | The pricing page says B2B is needed for enterprise connections, self-service SSO and SCIM; we use none of these at first | *to confirm* with Auth0 that a B2C plan is acceptable for our use |
| Region | Public cloud lists US, UK, Europe, Australia, Japan and Canada | Documented by Auth0; *confirm* when creating the tenant |

**Projected monthly cost** (FleetOps users are carrier office staff; drivers use the Samsara app first,
so a 15–30 truck carrier is roughly 5–15 users):

| Active users | About how many carriers | Free | Essentials (B2C tab) | Essentials (B2B tab) |
| --- | --- | --- | --- | --- |
| 100 | 7–20 | $0, no MFA | $35 (500 tier, verified) | $150 (500 tier, to confirm) |
| 1,000 | 70–200 | $0, no MFA | read from slider | read from slider |
| 5,000 | 350–1,000 | $0, no MFA | read from slider | read from slider |
| 25,000 | 1,700+ | $0, no MFA (at the limit) | read from slider | read from slider |

Exact prices at 1,000, 5,000 and 25,000 users aren't printed on the pricing page text; they come from
its slider. We don't invent them. **Recommendation:** develop on Free now; before the real-data pilot
approve Essentials so MFA can be enforced (ID-5). No purchase without founder approval.

## 8. Conflicts with FND-07 to FND-10 and how they are handled

| # | Finding | Resolution |
| --- | --- | --- |
| 1 | `user_account` has no link to an external identity and no account status | ID-1 adds `external_identity` (issuer, subject → user) and `user_account.status` as **new** migrations |
| 2 | `membership.status` is `active`/`removed`; the founder requires **suspended** memberships | ID-1 migration widens the check to `active`/`suspended`/`removed`; `MembershipGate` already lets only `active` through |
| 3 | Finding a user by issuer + subject must happen before we know the user, but `user_account` RLS shows only "self" or members | `external_identity` RLS shows only the row matching transaction-local `app.idp_issuer` + `app.idp_subject`, which the API sets from the **validated** token |
| 4 | SEC-01 says the tenant never comes from request headers; the selected organization must travel from the web server to the API | **CR-28 approved with conditions** (4 Dec 2026): the header is untrusted input; see section 10 and ADR-0004 part 3 addendum |
| 8 | `MembershipGate` checks once at the start of work; a revocation during a long request could be missed | ID-1 re-checks membership inside every business transaction (`FOR SHARE`) |
| 5 | `MembershipGate` takes the user from its caller | ID-1's request filter supplies it from the validated token only |
| 6 | Roles: SRS codes `admin`, `support` vs. "Administrator", "Customer Support" | Same roles; database codes stay; screens show the full names |
| 7 | FND-10 needs endpoints | Starts with ID-1's first endpoints, completed in ID-4 |

No completed work is rebuilt. #56 (FND-08) and #57 (FND-09) stay as reviewed.

## 9. New dependencies (stated per AGENTS.md)

- `spring-boot-starter-oauth2-resource-server` (managed by Spring Boot 4.2.0): JWT validation. ID-1.
- `@auth0/nextjs-auth0` 4.33.0 (latest on npm, 4 Dec 2026; supports Next.js 16 and React 19). ID-2.
- A local test OIDC provider for Playwright in CI (choice made and justified in ID-2).

## 10. Approved clarifications (founder, 4 Dec 2026)

### 10.1 Session policy and which layer enforces it

| Layer | Standard users | Privileged users (owner, admin, accounting, manager) | Enforced by |
| --- | --- | --- | --- |
| API access token | 15 min | 15 min | Auth0 API setting (900 s); API rejects expired tokens |
| Application session (web) idle | 8 h | 30 min | SDK `inactivityDuration` 8 h for everyone, plus FleetOps middleware ending privileged sessions after 30 min idle |
| Application session (web) absolute | 7 days | 12 h | SDK `absoluteDuration` 7 days, plus FleetOps middleware ending privileged sessions after 12 h from sign-in |
| Auth0 refresh token | absolute 7 days, rotation on | same token, but the app session ends first | Auth0 application settings; rotation never extends the absolute lifetime |
| Auth0 SSO session (Universal Login) | shorter than or equal to the app session | — | Auth0 tenant settings; after an application session ends, sign-in starts with `prompt=login` so a remaining Auth0 session can't silently sign the person back in |

A person with several roles gets the stricter column. The SDK defaults are 1 day idle and 3 days absolute
(verified, SDK `EXAMPLES.md`), so the values above are always set explicitly. Sensitive operations (for
example role changes, bank details) can require sign-in within the last few minutes (`max_age`), built
with ID-5.

### 10.2 Sessions and revocation

- **Where sessions live:** by default the SDK keeps the session encrypted in a browser cookie; it supports a
  server-side `sessionStore` (`get`, `set`, `delete`, optional `update`, and `deleteByLogoutToken` for
  back-channel logout) (verified, SDK `EXAMPLES.md`). **Proposal for ID-2:** a server-side store, so a
  session can be ended remotely (forced termination, stolen session). Where it lives (a dedicated table
  reached through the API, or a separate least-privilege database role) is decided in ID-2.
- **Logout:** the SDK's `/auth/logout` revokes the session's refresh token and ends the Auth0 session
  (verified, SDK `EXAMPLES.md`).
- **Disabling a FleetOps account or membership** is enforced by the API on the next request, whatever
  Auth0 says. It does **not** revoke Auth0 refresh tokens by itself; ID-2/ID-3 add the Management API call
  and session-store deletion, and until then nobody may claim it does.
- **Stolen session:** with a server-side store, an admin action (later) or the person's "sign out
  everywhere" deletes all their sessions; refresh tokens are revoked through the Management API.

### 10.3 Identity mapping and the first account

- Only issuer + subject identifies a person. Accounts are **never** linked by matching email.
- Carriers and their first owner are created by the operator-only `provision_organization` function
  (#63; founder decision after the ID-1 review): reusable for each new carrier, atomic, duplicate slugs and
  conflicting identities rejected, an existing identity can own another organization (matched by issuer +
  subject, never email), every outcome recorded. **No public endpoint.** See
  `docs/engineering/operations/provisioning.md`.
- External-identity RLS and the transaction-local identity settings get the same pool-leak test as FND-09.

### 10.4 Invitations (ID-3; verify the Auth0 mechanism first)

- Bound to one organization, one email and the roles the inviter is allowed to grant.
- Only a hash of the invitation token is stored; tokens expire in 7 days and work once.
- Acceptance is one database transaction: the token is consumed, the identity linked, the membership and
  roles created, or nothing happens. Concurrent acceptance is tested; duplicate memberships are impossible
  (unique key).
- The accepting identity must have a **verified email** equal to the invitation's email.
- Auth0 Management API calls (create the user, password-setup email) use a separate machine-to-machine
  credential with the smallest scopes needed. The exact Auth0 invitation and password-setup mechanism is
  verified with the dev tenant before ID-3 starts.

### 10.5 MFA evidence (verify before ID-5)

Auth0 documents the `amr` claim (with `mfa`) in the **ID token**, and it is not added again for
refresh-token flows (verified, Auth0 step-up guide). The API only sees access tokens, so ID-5 starts with a
spike on the dev tenant: a Post-Login Action that records MFA completion and adds a namespaced claim (with
a timestamp) to access tokens, including after refresh. ID-5 is built only on behaviour proven there, with
tests for missing, false and stale evidence.

### 10.6 Authorization in ID-1

Spring Security denies every route by default. ID-1 opens only `/actuator/health` (public) and
`/api/v1/me` (any valid token; returns only the caller's own account and memberships). Every later
business endpoint arrives with its role rule and negative tests (ID-4 adds the full matrix and the build
check that fails an endpoint without them).

### 10.7 Production configuration guard

At start-up the API refuses to run when the environment is staging or production and: the issuer is not
`https`, is `localhost` or a `.local` name, or matches the development tenant; the audience is missing; or a
JWK set other than the issuer's is configured. Test keys exist only in test sources. CI uses the same
validation code with a test issuer; production validation is never weakened for CI.

### 10.8 Before buying a production plan

Check and record: whether a B2C plan is allowed for a commercial B2B SaaS; the exact MFA factors included;
Canadian hosting and data residency for our tenant; prices at realistic growth (section 7); privacy and
contract terms (data processing agreement); startup-program eligibility. No purchase without founder
approval. Identity stays portable through OIDC standards.

