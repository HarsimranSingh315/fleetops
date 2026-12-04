# ADR-0004: Tenant isolation — roles, tenant tables and tenant context

- **Status:** Accepted for the role part (FND-07) when the founder merges the pull request;
  row-level security tables (FND-08) and per-transaction tenant context (FND-09) extend this file
- **Date:** 2026-12-04
- **Deciders:** Founder (approver); Claude (author)
- **Requirements:** CR-13, SEC-02, SEC-08 (later); issue FND-07 (#11)

## Context

FleetOps keeps many carriers' data in one PostgreSQL database. Row-level security (RLS) is what stops
one carrier seeing another's rows, but RLS does nothing for a role that owns the table, is a superuser
or has `BYPASSRLS`, and a role that owns tables can switch RLS off. If the running API logged in with
the same role that creates the tables, a single code bug or injected SQL could read every tenant.

## Decision

Three login roles, created by `services/api/src/main/resources/db/bootstrap/roles.sql` (run by an
administrator; `make up` runs it locally through `scripts/db-roles.sh`):

| Role | Used by | Can | Cannot |
| --- | --- | --- | --- |
| `fleetops_owner` | Flyway migrations only | Own the `fleetops` schema and every table in it | Superuser, create roles or databases, bypass RLS |
| `fleetops_app` | The running API | `SELECT`, `INSERT`, `UPDATE`, `DELETE` on rows, use sequences | Own anything, `ALTER`, `DROP`, `TRUNCATE`, create tables/schemas/temp tables, turn RLS off, `SET ROLE` to the owner, read the migration history |
| `fleetops_operator` | People who provision carriers (#63); NOLOGIN group granted to a named operator login | Execute `provision_organization` and `record_provisioning_failure` only | Touch tables directly, log in by itself |
| `fleetops_readonly` | Reports (later); **cannot log in yet** | `SELECT` | Log in, write anything; also subject to RLS |

- All FleetOps tables live in one schema, `fleetops`, owned by `fleetops_owner`. Nobody else can
  create objects in it or in `public`.
- Row privileges come from `ALTER DEFAULT PRIVILEGES` in the first migration, so every future table
  gets them automatically. Insert-only tables (audit, SEC-08) revoke `UPDATE` and `DELETE` in their
  own migration.
- The API has two sets of credentials in configuration: `FLEETOPS_DB_USER`/`PASSWORD` (app role) and
  `FLEETOPS_DB_MIGRATION_USER`/`PASSWORD` (owner). Locally and in CI, Flyway runs at API start-up.
  **In staging and production** `FLEETOPS_DB_MIGRATE_ON_START=false`: migrations run as a separate
  deploy step and the running API never receives the owner password (engineering plan, deploy step 2).
- Each environment gets its own passwords from its secret store. The database administrator
  (superuser) password is used only to run `roles.sql`.

## Options rejected

- **One role for everything** (what we had in B2): simplest, but the API could alter or drop tables
  and RLS would not apply to it.
- **Owner role with `SET ROLE` to the app role per request:** a bug that skips `SET ROLE` runs as owner.
- **Roles created by a Flyway migration:** the owner would need `CREATEROLE`, which is close to
  superuser. Creating roles stays an administrator step.

## Consequences

- `make up` now also creates the roles. Developers with a `.env` from before this change recreate it
  (`mv .env .env.old`, `make env`, `make db-reset`); `scripts/db-roles.sh` explains this if it detects
  an old file.
- Tests run the same `roles.sql` and connect exactly like production (`PostgresIntegrationTest`).
- `DatabaseRolesTest` (`CR13_*`) proves each "cannot" above against real PostgreSQL 17.
- The hosting choice (F-04) must allow running `roles.sql` as an administrator on the managed
  database; all three candidate hosts do (to be confirmed at FND-21).

## Review of 4 Dec 2026 (founder request, after merge)

| Check | Result |
| --- | --- |
| Role permissions | As in the table above; proven by `DatabaseRolesTest` |
| Migration credentials | Separate login (`fleetops_owner`). Locally and in CI the API process also holds it to run Flyway at start; staging and production must set `FLEETOPS_DB_MIGRATE_ON_START=false` and run migrations as a deploy step |
| Default privileges | New tables give the app exactly `SELECT, INSERT, UPDATE, DELETE` (tested); audit tables must revoke `UPDATE, DELETE` in their own migration |
| Could the read-only role get around tenant isolation? | **Yes, in one way.** It obeys RLS, but any role can set `app.org_id` itself, so whoever holds its password could read any tenant by choosing it. **Fixed:** `fleetops_readonly` is now `NOLOGIN`. Reporting gets its own design (how the tenant is chosen and by whom) before it gets a login |
| Could the app role give itself a default tenant? | Tested by `CR13_appRoleCannotSetItsOwnDefaultTenant` (a role-level `app.org_id` would defeat "deny when unset") |

The same "any role can choose `app.org_id`" property applies to `fleetops_app`. That is by design: the API
is the trusted code that chooses the tenant from the signed-in membership (FND-09). It is why SQL injection
must stay impossible (parameterised queries only) and why FND-10 tests cross-tenant access on every endpoint.

## Part 2: tenant tables (FND-08, #12)

- Every table with `organization_id` has row-level security **enabled and forced** and a policy
  `organization_id = fleetops.current_org_id()`. `current_org_id()` reads `app.org_id` and returns NULL when
  it is unset or empty (what a pooled connection holds after a transaction), so no tenant means no rows.
- `organization` uses its own `id` as the tenant key. `user_account` has no `organization_id` because one
  person can belong to several carriers: a row is visible to the person (`app.user_id`) and to organizations
  where they have an active membership.
- Foreign keys between tenant tables include `organization_id` (e.g. `membership_role` →
  `membership (organization_id, id)`), so a row can never point at another tenant's row.
- `TenantIsolationTest` also checks the catalog: any **future** table without forced RLS and a policy, or any
  foreign key between tenant tables without `organization_id`, fails the build.

## Part 3: tenant context per transaction (FND-09, #13)

- `MembershipGate.asMember(user, organization, work)` is the only way application code gets a tenant. It
  checks for an **active** membership (with RLS already limited to that organization) and otherwise
  throws `TenantAccessDenied` with no detail, so a non-member, a removed member and an unknown
  organization look the same (SEC-01; the API maps it to 404 once sign-in exists, FND-12).
- `TenantContext` holds the organization and person for the current thread. It refuses to change tenant
  inside a transaction or to switch from one tenant to another, and always clears itself afterwards.
- `TenantAwareTransactionManager` (the application's only transaction manager) runs
  `set_config('app.org_id', …, true)` and `set_config('app.user_id', …, true)` at the start of **every**
  transaction, writing an empty value when there is no tenant. These are transaction-local (`SET LOCAL`),
  so a pooled connection never carries a tenant into other work.
- Queries outside a transaction get no tenant and therefore no tenant rows.
- `TenantContextTest`: 1,000 interleaved units of work for two tenants and for no tenant, some rolled back
  on purpose, over a 2-connection pool, with no leak.

### Part 3 addendum: CR-28 and concurrent revocation (approved 4 Dec 2026, built in ID-1, #60)

- The organization-selection header is **untrusted input**. The user comes only from a validated access
  token; account status, active membership and organization lifecycle (closed → refused) are checked before
  any tenant work, and a direct API call with another organization's ID gets the same 404 as an unknown one.
- `MembershipGate` checks once when work starts; ID-1 also re-checks the membership **inside every business
  transaction** (`SELECT … FOR SHARE` on the membership row, in the same transaction that sets
  `app.org_id`). A revocation committed before the transaction starts is seen; one attempted during the
  transaction waits until it ends. So no business change commits after a revocation has committed.
- `TenantContext` already refuses switching organization; ID-1 extends this so nested calls can't change
  the user either.
- `external_identity` lookups use their own transaction-local settings (`app.idp_issuer`,
  `app.idp_subject`) with RLS, and get the same pool-leak test as FND-09.
