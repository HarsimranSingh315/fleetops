# ADR-0005: Managed identity with Auth0

- **Status:** Accepted (founder decision F-03, 4 Dec 2026). Implemented in increments ID-1 to ID-6
  (see [identity plan](../engineering/identity-plan.md)); each increment needs founder approval
- **Date:** 2026-12-04
- **Deciders:** Founder (decision); Claude (author)
- **Requirements:** PLT-02, PLT-03, PLT-04, SEC-01, SEC-07, SEC-13; ADR-004, ADR-014

## Context

FleetOps needs sign-in, password reset, MFA and abuse protection for staff of many carriers. Building
password storage and MFA ourselves is high-risk for a small team. Tenancy, memberships and roles are
business rules and already live in PostgreSQL with row-level security (ADR-004).

## Decision

1. **Auth0 authenticates; FleetOps authorizes.** Auth0 Universal Login, OpenID Connect, Authorization
   Code Flow with PKCE. FleetOps never stores passwords and never builds its own reset or MFA.
2. **The web app is the OIDC client** (Regular Web Application) using the official
   `@auth0/nextjs-auth0` SDK on the server. The browser holds only an encrypted, `HttpOnly`, `Secure`,
   `SameSite=Lax` session cookie; access and refresh tokens never reach browser JavaScript or
   `localStorage` (ADR-014).
3. **The API is an OAuth 2.0 resource server** (Spring Security). It accepts only access tokens for the
   FleetOps API audience and validates signature (JWKS), issuer, audience, expiry and not-before. ID
   tokens are refused (wrong audience and token type).
4. **PostgreSQL is the source of truth** for organizations, users, memberships, roles and permissions.
   Role or organization claims in a token are never trusted. FleetOps generates its own UUIDs; the
   external identity is mapped by **issuer + subject** in its own table.
5. **Organization selection (CR-28, approved with conditions).** The web server sends the selected
   organization in a header, which the API treats as **untrusted input**. The user comes only from the
   validated access token; account status, active membership, organization lifecycle and operation
   permissions are checked before any tenant work, and membership is re-checked inside each business
   transaction. RLS is the second, independent control.
6. **Auth0 Organizations and other proprietary authorization features are not used** for tenancy.
7. **Separate Auth0 tenants** for development, staging and production. CI never calls Auth0: tests sign
   their own tokens with a test key served from a local JWKS endpoint, through the same validation code.
   There is no test-only login path in the application, so nothing needs disabling in production.
8. **Fail closed.** If Auth0 or its keys can't be reached, requests without a verifiable token get 401;
   nothing falls back to "allow".
9. **No self-registration.** People join by invitation only (FND-13).
10. **MFA for owner, admin, accounting and manager** (PLT-03), mandatory before any real-data pilot.
    Auth0 documents the `amr` claim in the **ID token**, not the access token, and it is absent on
    refresh-token flows. The API therefore needs a documented, tested mechanism (for example a Post-Login
    Action that records MFA evidence and adds a namespaced claim to access tokens, including after
    refresh). This is verified with a real tenant before ID-5 is built; it also needs a paid plan.
11. **Session policy (approved 4 Dec 2026).** Standard users: access token 15 min, idle 8 h, absolute
    7 days. Privileged users (owner, admin, accounting, manager): access token 15 min, idle 30 min,
    absolute 12 h, MFA, and recent or step-up authentication for sensitive operations. A person with
    several roles gets the strictest policy. Refresh-token rotation never extends the absolute limit,
    and an expired application session forces a real sign-in (no silent re-authentication).
12. **Carrier provisioning (#63, founder decision 4 Dec 2026):** organizations and their first owner are
    created by `fleetops.provision_organization`, executable only by the `fleetops_operator` role, through
    `scripts/provision-organization.sh`. Reusable for each new carrier until self-service onboarding
    exists. There is no public endpoint. Procedure: `docs/engineering/operations/provisioning.md`.
13. **Accounts are never linked by matching email.** Only issuer + subject identifies a person; an
    invitation links a new identity, and only after Auth0 confirms the email is verified.

## Options rejected

- **Spring Security with our own password store:** most control, but we would own password storage,
  reset, MFA and attack protection.
- **Auth0 Organizations as the tenant model:** ties tenancy to one vendor and duplicates what PostgreSQL
  and RLS already enforce.
- **Tokens in the browser (SPA pattern):** exposes tokens to cross-site scripting.

## Consequences

- One new backend dependency (`spring-boot-starter-oauth2-resource-server`) and one web dependency
  (`@auth0/nextjs-auth0`), both stated in their pull requests.
- New tables and states (identity mapping, account status, suspended membership) arrive as new
  migrations; merged migrations are not edited.
- Cost: Auth0 Free approved for development; a paid plan is needed for MFA before the pilot, after the
  commercial checks in the identity plan (founder approval).
- Disabling a FleetOps account or membership takes effect on the next request, independently of Auth0.
  It does **not** revoke Auth0 refresh tokens unless that call is built (planned in ID-2/ID-3).
- Vendor exit: users and roles live in our database, and identities are mapped by issuer + subject, so a
  second provider can be added by mapping new identities to the same users.
