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
5. **Organization selection** is kept in the server-side session and sent by the web server to the API.
   The API checks an active membership on **every** request (`MembershipGate`, FND-09) before any
   tenant work; RLS is the second, independent control. A proposed change request (CR-28) aligns the
   SEC-01 wording with this.
6. **Auth0 Organizations and other proprietary authorization features are not used** for tenancy.
7. **Separate Auth0 tenants** for development, staging and production. CI never calls Auth0: tests sign
   their own tokens with a test key served from a local JWKS endpoint, through the same validation code.
   There is no test-only login path in the application, so nothing needs disabling in production.
8. **Fail closed.** If Auth0 or its keys can't be reached, requests without a verifiable token get 401;
   nothing falls back to "allow".
9. **No self-registration.** People join by invitation only (FND-13).
10. **MFA for owner, admin, accounting and manager** (PLT-03) is enforced by the API from the token's
    authentication-method claim before any real-data pilot. It needs a paid Auth0 plan (see cost review).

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
- Cost: free while developing; a paid plan is needed for MFA before the pilot (founder approval).
- Vendor exit: users and roles live in our database, and identities are mapped by issuer + subject, so a
  second provider can be added by mapping new identities to the same users.
