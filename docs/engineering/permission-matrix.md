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
| `charges.propose` | ✓ | ✓ | | ✓ | | ✓ | |
| `charges.approve` | ✓ | | | | | ✓ | |
| `billing.policy` | ✓ | | | | | | |
| `orders.terms` | ✓ | | | | | ✓ | |
| `problems.manage` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | |
| `billing.hold_release` | ✓ | | ✓ | | | | |
| `documents.upload_receipts` | ✓ | | | | | ✓ | |
| `work.load_owner` | ✓ | ✓ | ✓ | ✓ | | | |
| `work.assign` | ✓ | ✓ | ✓ | | | | |
| `work.claim` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | |
| `charges.read` | ✓ | ✓ | | ✓ | | ✓ | |
| `documents.financial.read` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | |

**`billing.read`** (WF-04 A1, #103; founder decision, 12 Dec 2026). Owner, admin and accounting see the
read-only "ready to bill" queue. Approving charges, issuing invoices and overriding readiness will be separate
permissions, added with those features. Dispatchers will later see operational blockers only; manager, support
and driver get nothing for now.

**`charges.read`, `documents.financial.read`** (ADR-0028 step 1; founder approval, 14 Dec 2026). Reading money is
separate from proposing a charge, and reading a financial document's file is separate from seeing the board. Both
are granted to **exactly** the roles that could read the same data before (`charges.propose` and `loads.view`), so
nobody's access changed; a test checks that. Who keeps them is a later founder decision after carrier testing
(ADR-0028 step 2).

**`customers.view`, `customers.manage`, `orders.customer`** (WF-04 A2, #113; proposed with the founder's
12 Dec 2026 directive for "dedicated customer permissions", to confirm). Owner, admin and accounting keep the
billing profiles. Manager and dispatcher can see them; the dispatcher also chooses which customer pays when
taking an order, and accounting can correct that choice. Support and driver see no customers.

**`orders.terms`** (WF-04 A2.1, #120; founder decision, 12 Dec 2026). Only owner and accounting amend an
order's commercial terms (a new version, with a reason) or review an older order that has no terms. Changing
an order's billing customer after it was first set is such an amendment, so it needs this permission too.

**Charge actions in charge reads** (G-7, #94; founder approval, 14 Dec 2026). Each charge in
`GET /api/v1/loads/{id}/charges` and `GET /api/v1/loads/{id}/charges/{chargeId}` carries `permittedActions` and
`selfApproval` for the caller, worked out by the same rule the charge commands use (`ChargeEligibility`), so a
read never offers an action the command would refuse.

**Permissions in `/me`** (G-8, #94; founder approval, 15 Dec 2026). Each active membership in `GET /api/v1/me` carries
`membershipId` and `permissions`: the keys its current roles grant in **that** organization, worked out by
`RolePermissions.effective` from this table. While the organization is suspended, only reading permissions
(`profile.read`, `loads.view`, `billing.read`, `customers.view`, `charges.read`, `documents.financial.read`) are
listed, because every write there is refused; a new permission counts as a write until it is added to that list.
Removed or suspended memberships aren't listed. The website uses these only to show or hide controls; **every
request is checked again by the API**, which never trusts a client's idea of its permissions.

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
| `GET /api/v1/me` | account (any FleetOps account; with an organization selected, an active member there; each membership has `membershipId` and `permissions`, G-8) |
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
| `POST /api/v1/loads/{id}/receipts` | `documents.upload_receipts` (A4.2, #147; idempotent; a delivered load only; documentType rate_confirmation (#152; never changes the order's terms), lumper_receipt, scale_ticket or other_receipt; same scan and storage as other documents; another organization's load: 404) |
| `POST /api/v1/loads/{id}/documents` | `loads.dispatch` (idempotent; a delivered load only; documentType pod, bol, rate_confirmation, lumper_receipt, scale_ticket or other_receipt (#138); virus-scanned before it is stored; another organization's load: 404) |
| `GET /api/v1/loads/{id}/documents` | `loads.view` (another organization's load: 404; without `documents.financial.read`, rate confirmations and receipts are listed without file name, size or fingerprint, ADR-0028) |
| `GET /api/v1/loads/{id}/documents/{documentId}/content` | `loads.view`; a rate confirmation or receipt also needs `documents.financial.read` (403 without it, ADR-0028) (always a download; another organization's document: 404) |
| `GET /api/v1/documents/pods` | `loads.view` |
| `GET /api/v1/billing/readiness` | `billing.read` (read-only; paged; the selected organization's delivered loads only) |
| `PUT /api/v1/loads/{id}/owner` | `work.load_owner` (#153; idempotent; expected version, 0 when never set; an active member of this organization or none) |
| `GET /api/v1/loads/{id}/owner` | `loads.view` (current owner and history) |
| `POST /api/v1/work/items/{itemId}/assign` | `work.assign` (#153; idempotent; the person must be an active member whose role can resolve the item; no person = unassign) |
| `POST /api/v1/work/items/{itemId}/claim` | `work.claim` (#153; idempotent; only items the caller can act on now and nobody active holds) |
| `POST /api/v1/work/items/{itemId}/release` | `work.claim` (#153; idempotent; only your own) |
| `GET /api/v1/work/items/{itemId}/assignment` | `loads.view` (current assignment and history) |
| `GET /api/v1/work/items/{itemId}/eligible-assignees` | `work.assign` (G-5; the item must be visible to the caller, else 404; every active office member with `eligible` and a reason: cannot-see, cannot-act, set-this-hold; names and roles only) |
| `GET /api/v1/work/people` | `loads.view` (G-5; names and active status of office members and of anyone named in assignments, load owners or problems; a person no longer active is listed without a name; no contact details) |
| `GET /api/v1/work/action-required` | `loads.view` (G-1, #155; amounts and financial blockers only with `billing.read`; paged, filtered and sorted on the server) |
| `GET /api/v1/customers` | `customers.view` (paged, searchable) |
| `GET /api/v1/customers/{id}` | `customers.view` (another organization's customer: 404) |
| `POST /api/v1/customers` | `customers.manage` (idempotent; a possible duplicate needs `confirmDuplicate`) |
| `PUT /api/v1/customers/{id}` | `customers.manage` (idempotent; needs the `version` it was read at) |
| `GET /api/v1/orders/{id}/customer` | `customers.view` |
| `PUT /api/v1/orders/{id}/customer` | `orders.customer` (idempotent; active customers only; changing an existing customer also needs `orders.terms`) |
| `POST /api/v1/loads/{id}/charges` | `charges.propose` (idempotent) |
| `PUT /api/v1/loads/{id}/charges/{chargeId}` | `charges.propose` (idempotent) |
| `POST /api/v1/loads/{id}/charges/{chargeId}/approve` | `charges.approve` (idempotent) |
| `POST /api/v1/loads/{id}/charges/{chargeId}/reject` | `charges.approve` (idempotent) |
| `POST /api/v1/loads/{id}/charges/{chargeId}/void` | `charges.approve` (idempotent) |
| `POST /api/v1/loads/{id}/charges/{chargeId}/withdraw` | `charges.propose` (idempotent) |
| `GET /api/v1/loads/{id}/charges` | `charges.read` (ADR-0028: same roles as `charges.propose`; totals per currency; rejected, withdrawn and voided count nowhere) |
| `GET /api/v1/loads/{id}/charges/{chargeId}` | `charges.read` (ADR-0028; with its history) |
| `GET /api/v1/billing/policy` | `charges.approve` |
| `PUT /api/v1/billing/policy` | `billing.policy` (idempotent; turning it on needs a reason and exactly one possible approver: the owner) |

**`billing.policy`** (#122, founder decisions on #121, 12 Dec 2026). Only the owner turns the sole-approver
exception on or off. It is off by default, needs a reason, applies only while one member can approve charges,
and is suspended automatically (until turned on again) when an approver role or membership changes. Every use
is flagged on the charge and audited.
| `GET /api/v1/orders/{id}/terms` | `customers.view` (versions and differences from the current profile) |
| `POST /api/v1/orders/{id}/terms` | `orders.terms` (idempotent; reason and current version required) |
| `POST /api/v1/loads/{id}/problems` | `problems.manage` (idempotent; explicit billing impact; responsible person of this organization; evidence of this load) |
| `GET /api/v1/loads/{id}/problems` | `loads.view` (another organization's load: 404) |
| `GET /api/v1/loads/{id}/problems/{problemId}` | `loads.view` (with its history) |
| `PUT /api/v1/loads/{id}/problems/{problemId}` | `problems.manage` (idempotent; open problems only; a hold is released only through `release-hold`) |
| `POST /api/v1/loads/{id}/problems/{problemId}/resolve` | `problems.manage` (idempotent; resolution required) |
| `POST /api/v1/loads/{id}/problems/{problemId}/cancel` | `problems.manage` (idempotent; reason required) |
| `POST /api/v1/loads/{id}/problems/{problemId}/release-hold` | `billing.hold_release` (idempotent; reason required; open or closed problem; not by the person who set the hold, #145) |

Expected answers per endpoint and caller (including other organizations, people without an account and
anonymous callers) are written out by hand in `PermissionMatrixTest`, independently of this table and of
the code.
