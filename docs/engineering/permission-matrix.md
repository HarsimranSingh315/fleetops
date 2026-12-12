# Permission matrix

Canonical table of who may do what in FleetOps (ID-4, issue #19; SEC-07). Founder-approved on 5 Dec 2026.

- **Deny by default.** A role grants only the permissions marked here. Every API endpoint declares its
  access level with `@Access`; the API refuses to start if one doesn't (`AccessInventory`).
- **Roles come from PostgreSQL**, as the member's current roles in the selected organization. Token
  claims are never used for this.
- **Checked twice.** An early check runs before the controller (`AccessInterceptor`). The service that
  writes checks again inside its own transaction. Every role change first locks the member's row
  (`V202612052200`), so a check and its write always see the same roles. This covers the caller's roles,
  and also the **target's**: a service locks the target's membership before reading its roles (for
  example, an admin can't remove someone who is being promoted to owner at that moment).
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
| `orders.create` | ✓ | ✓ | | ✓ | | | |
| `loads.view` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | |
| `loads.assign` | ✓ | ✓ | | ✓ | | | |
| `loads.dispatch` | ✓ | ✓ | | ✓ | | | |
| `billing.read` | ✓ | ✓ | | | | ✓ | |
| `customers.view` | ✓ | ✓ | ✓ | ✓ | | ✓ | |
| `customers.manage` | ✓ | ✓ | | | | ✓ | |
| `orders.customer` | ✓ | ✓ | | ✓ | | ✓ | |
| `orders.terms` | ✓ | | | | | ✓ | |
| `charges.propose` | ✓ | ✓ | | ✓ | | ✓ | |
| `charges.approve` | ✓ | | | | | ✓ | |
| `billing.policy` | ✓ | | | | | | |

**`billing.read`** (WF-04 A1, #103; founder decision, 12 Dec 2026). Owner, admin and accounting see the
read-only "ready to bill" queue. Approving charges, issuing invoices and overriding readiness will be separate
permissions, added with those features. Dispatchers will later see operational blockers only; manager, support
and driver get nothing for now.

**`customers.view`, `customers.manage`, `orders.customer`** (WF-04 A2, #113; proposed with the founder's
12 Dec 2026 directive for "dedicated customer permissions", to confirm). Owner, admin and accounting keep the
billing profiles. Manager and dispatcher can see them; the dispatcher also chooses which customer pays when
taking an order, and accounting can correct that choice. Support and driver see no customers.

**`orders.terms`** (WF-04 A2.1, #120; founder decision, 12 Dec 2026). Only owner and accounting amend an
order's commercial terms (a new version, with a reason) or review an older order that has no terms. Changing
an order's billing customer after it was first set is such an amendment, so it needs this permission too.

**`charges.propose`, `charges.approve`, `billing.policy`** (WF-04 A3a, #122; ADR-0023, founder decisions
12 Dec 2026 on #121). Owner, admin, dispatcher and accounting see a load's charges and propose them. Owner and
accounting approve, reject and void, but never a charge they proposed themselves, unless the owner has turned on
the sole-approver exception (`billing.policy`, owner only), which applies only while one member can approve and
is suspended automatically when that changes. Rejecting one's own proposal (taking it back) is allowed.
`billing.override` and `invoices.issue` are not added yet: they come with A5 and WF-04 C.

**`/me` and `profile.read`.** Every active FleetOps account may read its own account through
`GET /api/v1/me`, including **before choosing an organization**: the website needs it to show the
organization picker. So `/me` uses the `account` access level and doesn't consult this table. With an
organization selected, the caller must be an active member there, or the answer is 404. `profile.read`
is granted to every role, so the table agrees with that. It is kept for future per-organization profile
screens. (Clarified after the independent review of PR #72.)

**`orders.create` and `loads.view`** (WF-01, #81; ADR-0009; founder choice, 6 Dec 2026). Owner, admin and
dispatcher create an order with its load and stops; manager, support and accounting see the dispatch board
but don't create; drivers see neither until the driver features. The services check both permissions again
inside their transaction (`CurrentPermissions`).

**`loads.assign`** (WF-02, #87; ADR-0019; founder choice, 6 Dec 2026). Owner, admin and dispatcher assign a
driver and a truck to a planned load. Seeing who is free uses `loads.view`, so the office roles see
availability and assignments but don't assign.

**`loads.dispatch`** (WF-03, #91). The roles that assign also dispatch a load and record its stop events
(arrived, departed) from the office. The office roles see the progress on the board but don't change it.
The same roles add proof of delivery (POD) to a delivered load (WF-03 slice B); the office roles see and
download it. A separate document permission can come later if a carrier wants other people to upload.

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
| `POST /api/v1/orders` | `orders.create` (idempotent: needs an `Idempotency-Key`) |
| `GET /api/v1/loads` | `loads.view` |
| `GET /api/v1/loads/{id}` | `loads.view` (another organization's load: 404) |
| `POST /api/v1/loads/{id}/assignment` | `loads.assign` (idempotent: needs an `Idempotency-Key`; another organization's load: 404) |
| `GET /api/v1/resources/availability` | `loads.view` |
| `POST /api/v1/loads/{id}/dispatch` | `loads.dispatch` (idempotent; another organization's load: 404) |
| `POST /api/v1/loads/{id}/stops/{stopId}/events` | `loads.dispatch` (idempotent; another organization's load: 404) |
| `POST /api/v1/loads/{id}/documents` | `loads.dispatch` (idempotent; a delivered load only; virus-scanned before it is stored; another organization's load: 404) |
| `GET /api/v1/loads/{id}/documents` | `loads.view` (another organization's load: 404) |
| `GET /api/v1/loads/{id}/documents/{documentId}/content` | `loads.view` (always a download; another organization's document: 404) |
| `GET /api/v1/documents/pods` | `loads.view` |
| `GET /api/v1/billing/readiness` | `billing.read` (read-only; paged; the selected organization's delivered loads only) |
| `GET /api/v1/customers` | `customers.view` (paged, searchable) |
| `GET /api/v1/customers/{id}` | `customers.view` (another organization's customer: 404) |
| `POST /api/v1/customers` | `customers.manage` (idempotent; a possible duplicate needs `confirmDuplicate`) |
| `PUT /api/v1/customers/{id}` | `customers.manage` (idempotent; needs the `version` it was read at) |
| `GET /api/v1/orders/{id}/customer` | `customers.view` |
| `PUT /api/v1/orders/{id}/customer` | `orders.customer` (idempotent; active customers only; changing an existing customer also needs `orders.terms`) |
| `GET /api/v1/orders/{id}/terms` | `customers.view` (versions and differences from the current profile) |
| `POST /api/v1/orders/{id}/terms` | `orders.terms` (idempotent; reason and current version required) |
| `GET /api/v1/loads/{id}/charges` | `charges.propose` (totals per currency; rejected and voided count nowhere) |
| `POST /api/v1/loads/{id}/charges` | `charges.propose` (idempotent; exact decimals; possible duplicates need `confirmDuplicate` and a reason) |
| `GET /api/v1/charges/{id}` | `charges.propose` (with its history) |
| `PUT /api/v1/charges/{id}` | `charges.propose` (idempotent; proposed charges only; needs `version`) |
| `POST /api/v1/charges/{id}/approve` | `charges.approve` (idempotent; never one's own, except the audited exception; needs order terms in the same currency) |
| `POST /api/v1/charges/{id}/reject` | `charges.approve` (idempotent; reason required) |
| `POST /api/v1/charges/{id}/void` | `charges.approve` (idempotent; approved charges only; reason required) |
| `GET /api/v1/billing/policy` | `charges.approve` |
| `PUT /api/v1/billing/policy` | `billing.policy` (idempotent; turning it on needs a reason and exactly one possible approver) |

Expected answers per endpoint and caller (including other organizations, people without an account and
anonymous callers) are written out by hand in `PermissionMatrixTest`, independently of this table and of
the code.
