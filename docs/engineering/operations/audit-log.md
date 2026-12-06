# Reading the audit log (operator procedure)

FND-16 (#20), requirement SEC-08. Scope and founder clarifications are on issue #20 (5 Dec 2026). Until
the audit viewer (FND-19), only the operator reads the log, with a database query.

## What the guarantee is

The log is **append-only under normal database permissions**:

- The API role (`fleetops_app`) can only insert, and only its own role-change events for the current
  organization and person. It cannot read, update, delete or truncate the table, and it can't disable
  the trigger that refuses those, because it doesn't own the table.
- The website role (`fleetops_web`) can only call `web_session.record_session_event`.
- The reporting role (`fleetops_readonly`) gets nothing.
- A trigger refuses `UPDATE`, `DELETE` and `TRUNCATE` for everyone while it is enabled (SQLSTATE
  `FO405`), the administrator included.
- A privileged database owner can still change the schema (for example disable the trigger). That
  needs the owner or administrator login, which no application uses.

`AuditLogDatabaseTest` checks each of these.

## What is recorded

| Action | When | Who (`actor_kind`) |
| --- | --- | --- |
| `session.signed_in` | A website session was created | person |
| `session.signed_out` | A website session was ended | person |
| `session.signed_out_everywhere` | All the person's FleetOps sessions were ended (committed before Auth0 is called). `details`: sessions ended | person |
| `session.token_revocation_result` | After that, Auth0 was asked to revoke the refresh tokens. `details`: revocations Auth0 answered OK and failed. Only the counts are claimed | person |
| `invitation.created` | An invitation was saved. The email was handed to the mail server; delivery is not claimed | person |
| `invitation.revoked` | An open invitation was revoked or replaced | person |
| `invitation.accepted` | An invitation was accepted and the membership saved | person (the one who accepted) |
| `membership.roles_changed` | A member's roles changed. `details`: from and to roles | person |
| `membership.removed` / `membership.left` | A member was removed by someone else / removed themselves | person |
| `organization.provisioned` | The operator provisioned an organization | operator |
| `organization.status_changed` | The operator suspended, reactivated or closed it. `details`: from, to, and the `organization_status_change` row ID | operator |
| `request.refused` | A write (`POST`, `PUT`, `PATCH`, `DELETE`) by a signed-in FleetOps person was answered 403 or 404. `details`: endpoint pattern and refusal code | person |

A change and its event commit together, or neither does. A refusal is recorded in its own small
transaction, because the refused action is rolled back.

**Never in the log:**
- free text (the operator's reason stays in `organization_status_change`);
- email addresses, tokens or invitation links;
- IP addresses or browsers;
- full request addresses.

The database rejects any `details` key outside a fixed list, and any value that isn't a short ID,
status, role name, code or count.

**Organization on refusals:** kept only when the database confirms the person is an active member of
it. Otherwise it is empty. The organization header alone is never trusted.

## Reading it

With administrator access to the environment's database:

```
SELECT occurred_at, organization_id, actor_kind, actor_user_id, action, outcome, target_type, target_id,
       details, request_id
FROM fleetops.audit_event
ORDER BY occurred_at DESC
LIMIT 100;
```

To follow one request, match `request_id` with the `FleetOps-Request-Id` response header and the
`requestId` field in the API logs.

## When recording fails

If a refusal can't be recorded, the person still gets the original 403 or 404, and the API logs an
`ERROR` line starting with `AUDIT_WRITE_FAILED`. There is no alerting system yet (REL-11). Until
there is, search the API logs for `AUDIT_WRITE_FAILED` after any incident. When monitoring arrives,
it alerts on that marker.

The same applies to `session.token_revocation_result`: the sessions already ended, so a failure is
logged with `AUDIT_WRITE_FAILED` and the person is still signed out. A failure to record any other
event fails the change itself (they commit together), so the person sees an error and nothing is
changed.

Auth0 is never called while a database transaction or connection is held. A slow provider can't
delay other sign-ins or undo a sign-out (review of PR #74).

## Keeping and deleting

Audit rows are kept until the organization's data is deleted (PRV-05, later). Purging old rows
(PRV-04) and the owner/admin viewer (FND-19) are separate issues.
