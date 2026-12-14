# Proposal G-5: eligible assignees and people names for the work list

- **Status:** **Proposal** for founder approval (13 Dec 2026). Not started. One small PR to `main` when approved.
- **Issue:** #153 (work ownership), #104; plan: [frontend-workspace-implementation.md](../frontend-workspace-implementation.md) §4.
- **Requirements:** FIN-02, SEC-06, DSP-11 (existing rows in `traceability.csv`).

## Problem

1. **Assign dialog.** `POST /work/items/{id}/assign` refuses a recipient who can't act on that item (409
   `assignee-cannot-act`, #163). The screen should show only people who can act, and say why others can't, before
   the person clicks. Today the only member list is `GET /api/v1/memberships`, which needs `members.manage` (owner,
   admin), so a **manager can't fill the dialog**, and the web app must never compute eligibility itself.
2. **Names.** The action-required list and the assignment history return membership IDs
   (`responsibleMembershipId`, `loadOwnerMembershipId`, `changedBy`). Nobody without `members.manage` can turn an ID
   into a name, so the screen can't show "Luis Ortega (problem owner)".

## API

### `GET /api/v1/work/items/{itemId}/eligible-assignees`

- **Access:** `work.assign`, and the item must be visible to the caller (same rule as assign; otherwise 404).
- **Answer:** the item's current `assignmentVersion` and every **active** office member of the organization (drivers
  excluded), sorted by name:

```json
{
  "itemId": "CHARGES_PENDING:…",
  "assignmentVersion": 1,
  "people": [
    { "membershipId": "…", "displayName": "Marc Dubois", "roles": ["accounting"], "eligible": true, "reason": null, "current": false },
    { "membershipId": "…", "displayName": "Luis Ortega", "roles": ["dispatcher"], "eligible": false, "reason": "cannot-see", "current": false }
  ]
}
```

- **`reason`** (when `eligible` is false): `cannot-see` (the item is hidden from them), `cannot-act` (they see it but
  have no action on it), `set-this-hold` (they set the hold; separation of duties), `proposed-this-charge` (they
  proposed the only pending charge). Computed by **the same `canAct` used by assign** (`WorkOwnership`), so the
  dialog and the command can't disagree.
- No email, phone or other personal data. Inactive members are not listed (the row already says when a named person
  became inactive).
- Size: at most 500 members; above that, 422 `too-many-members` (no carrier is near this; revisit with real data).

### `GET /api/v1/work/people`

- **Access:** `loads.view`.
- **Answer:** `[{ "membershipId", "displayName", "active" }]` for the members named anywhere in the caller's work
  list (responsible people, load owners, history authors). Inactive people are included so history stays readable.
- No roles, email or contact details.

## Server-side rules

- Both reads run in the caller's organization under row-level security; another organization's item is 404.
- Eligibility is recomputed on every assign (the lookup is advice for the screen; the command still decides).
- Audit: reads are not audited (same as other reads).

## Tests (to be added to `traceability.csv`)

- `FIN02_eligibleAssigneesMatchWhatAssignAccepts` (for each person listed as eligible, assign succeeds; for each
  ineligible one, assign returns 409).
- `FIN02_eligibleAssigneesExplainWhyEachPersonCannotTakeTheItem` (cannot-see, cannot-act, set-this-hold,
  proposed-this-charge).
- `SEC06_eligibleAssigneesNeedWorkAssignAndAVisibleItem` (403 without `work.assign`; 404 for a hidden item).
- `SEC06_peopleListsOnlyNamesFromTheCallersOrganization`.
- Permission matrix, cross-tenant and audit catalogues.

## Size and order

About one day: two read endpoints in `WorkOwnershipController`, a query in `WorkOwnershipStore`, tests. No migration.
Build after UX-01, before the production assign dialog (frontend plan step 1).
