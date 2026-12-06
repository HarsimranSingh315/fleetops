# Suspending, reactivating or closing an organization (operator procedure)

FND-14 (#18), requirement PLT-05. Founder decisions on #18 (5 Dec 2026): only the platform operator
changes an organization's status, through a script; a suspended organization's writes answer 403
`organization-suspended`; leaving a suspended organization is not allowed ("read-only means read-only").

## What each status means

| Status | Members can sign in and read | Members can change anything | Scheduled jobs | Can change to |
| --- | --- | --- | --- | --- |
| `active` | Yes | Yes (by their roles) | Run | `suspended`, `closed` |
| `suspended` | Yes | No: every write is refused, leaving and accepting invitations included | Skipped | `active`, `closed` |
| `closed` | No: the organization is unreachable (404) | No | Skipped | Nothing: closed is final |

A suspended organization's members see a banner on the Account page: "This organization is suspended.
You can sign in and view, but not change anything. Contact FleetOps." The API answers every write with
403 and `code: organization-suspended`.

Exporting and deleting a closed organization's data comes later (PRV-05); closing does not delete
anything.

## How it is enforced

1. **Early check (API):** every `POST`, `PUT`, `PATCH` or `DELETE` with an organization selected reads the
   organization's status first and refuses if it isn't active. Each refusal is logged as a warning with
   the organization ID and the endpoint (no personal data).
2. **Database (defence in depth):** every tenant table has the trigger `aa_refuse_writes_unless_active`.
   It refuses any write in a suspended organization (SQLSTATE `FO423`, answered as the same 403) or a
   closed one (`FO410`). `OrganizationLifecycleDatabaseTest` fails the build if a tenant table is added
   without it. The exceptions are the operator's own records, `provisioning_record` and
   `organization_status_change`.
3. **No race:** each request's transaction holds its organization row (`FOR SHARE`, CR-28). A suspension
   waits for running requests to finish; every later request sees the new status.
4. **Jobs:** a scheduled job that works for one organization must use `TenantJobs.runIfActive`. It skips
   suspended and closed organizations and logs the skip.

## Who can run it

Only the `fleetops_operator` role (and the database administrator) can execute
`fleetops.set_organization_status`. The API, website and reporting roles cannot.
`OrganizationLifecycleDatabaseTest` checks this. There is no HTTP endpoint.

## Steps

1. Decide the reason. It is required (3 to 500 characters) and is kept with the change. Don't put
   personal data in it.
2. Run, with database administrator access to that environment:

   ```
   bash scripts/organization-status.sh <slug> suspended "<reason>"
   ```

   Use `active` to reactivate and `closed` to close. Locally this uses the Docker database. Elsewhere
   set `FLEETOPS_DB_ADMIN_PSQL` to a `psql` command for that database.
3. The script prints the new and previous status, or "Nothing changed." with the reason (unknown slug,
   already in that status, or the organization is closed).
4. Tell the organization's owner, outside FleetOps, what happened and why.

## Records

Until the audit log exists (FND-16), the record is `fleetops.organization_status_change`, readable only
by the database administrator:

```
SELECT changed_at, operator, organization_id, from_status, to_status, reason
FROM fleetops.organization_status_change ORDER BY changed_at DESC;
```

When FND-16 arrives, status changes also go to the audit log.
