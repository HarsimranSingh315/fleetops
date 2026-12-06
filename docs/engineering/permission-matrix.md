# Permission matrix

Canonical table of who may do what in FleetOps (ID-4, issue #19; SEC-07). Founder-approved on 5 Dec 2026.

- **Deny by default.** A role grants only the permissions marked here. Every API endpoint declares its
  access level with `@Access`; the API refuses to start if one doesn't (`AccessInventory`).
- **Roles come from PostgreSQL**, as the member's current roles in the selected organization. Token
  claims are never used for this.
- **Checked twice.** An early check runs before the controller (`AccessInterceptor`). The service that
  writes checks again inside its own transaction. Every role change first locks the member's row
  (`V202612052200`), so a check and its write always see the same roles.
- **Owner-only rules** sit on top of this table and are enforced in the services:
  - only an owner grants or removes the owner role, or removes an owner;
  - nobody changes their own roles;
  - an organization always keeps one active owner (a database trigger enforces this).
- **The code and this table must agree.** `PermissionMatrixDocumentTest` fails the build if they differ.
  A new business module adds its permissions here and in `RolePermissions` in the same pull request.

## Roles × permissions

| Permission | owner | admin | manager | dispatcher | support | accounting | driver |
|---|---|---|---|---|---|---|---|
| `profile.read` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `membership.leave` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `invitations.manage` | ✓ | ✓ | | | | | |
| `members.manage` | ✓ | ✓ | | | | | |

## Endpoints

| Endpoint | Access |
|---|---|
| `GET /api/v1/me` | account (any FleetOps account; with an organization selected, an active member there) |
| `POST /api/v1/invitations` | `invitations.manage` (plus the owner-only rule for the owner role) |
| `GET /api/v1/invitations` | `invitations.manage` |
| `DELETE /api/v1/invitations/{id}` | `invitations.manage` |
| `POST /api/v1/invitations/lookup` | public, with a valid invitation token in the body |
| `POST /api/v1/invitations/login-setup` | public, with a valid invitation token in the body |
| `POST /api/v1/invitations/accept` | identity (signed in, account not needed) |
| `GET /api/v1/memberships` | `members.manage` |
| `PATCH /api/v1/memberships/{id}/roles` | `members.manage` (plus the owner-only rules) |
| `DELETE /api/v1/memberships/{id}` | account; your own membership needs `membership.leave`, someone else's needs `members.manage` |

Expected answers per endpoint and caller (including other organizations, people without an account and
anonymous callers) are written out by hand in `PermissionMatrixTest`, independently of this table and of
the code.
