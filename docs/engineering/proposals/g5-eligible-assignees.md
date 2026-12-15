# Proposal G-5: eligible assignees and people names for the work list

- **Status:** **Approved** (founder, 14 Dec 2026) and **built** in the G-5 PR. Differences from the first draft are marked "As built".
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
  have no action on it), `set-this-hold` (they set the hold; separation of duties). Computed by **the same `canAct`
  used by assign** (`WorkOwnership`), so the dialog and the command can't disagree.
- As built: **`proposed-this-charge` was dropped.** A charge's proposer can always withdraw it, so they can act on the
  item and are eligible; the reason could never apply.
- No email, phone or other personal data. Inactive members are not listed (the row already says when a named person
  became inactive).
- Size: at most 500 members; above that, 422 `too-many-members` (no carrier is near this; revisit with real data).

### `GET /api/v1/work/people`

- **Access:** `loads.view`.
- **Answer:** `[{ "membershipId", "displayName", "active" }]`. As built: every active office member, plus anyone,
  active or not, named in the organization's assignments, load-owner history or problems (a superset of the work
  list's names, in one query). Inactive people are included so history stays readable, **without a name**: the
  database shows an account to an organization only through an active membership (existing `user_account` policy),
  and this read doesn't go around it. The screen shows "Former member".
- No roles, email or contact details.

## Performance (follow-up, Codex review of #169)

The first version judged each candidate with `itemsOfLoad`, which read the load's readiness, problems, ownership and
customer names again for every person. Now the load's facts are read **once per request**
(`ActionRequired.factsOfLoad`, `BillingReadiness.factsForLoad`), and each person's actions are worked out from them
with no database work (`ActionRequired.actionsOfLoad`, `BillingReadiness.evaluate(Facts, Viewer)`), using the same
rules as before. `DSP11_eligibleAssigneesMakeAFixedNumberOfQueriesWhateverTheStaffSize` counts the SQL statements of
the request (test-only `QueryCounter`) and requires the same count for a small office and one with 80 more people.

## Server-side rules

- Both reads run in the caller's organization under row-level security; another organization's item is 404.
- Eligibility is recomputed on every assign (the lookup is advice for the screen; the command still decides).
- Audit: reads are not audited (same as other reads).

## Tests (as built, requirement DSP-11)

- `DSP11_eligibleAssigneesMatchWhatAssignAcceptsAndSayWhy` (every person: eligible means assign answers 200,
  otherwise 409; the reasons; the current holder)
- `DSP11_eligibleAssigneesAndPeopleNeedTheRightAccessAndStayInTheOrganization` (403 without `work.assign`; 404 for
  an item the assigner can't see and for another organization; names only; an inactive person stays named)
- `DSP11_eligibleAssigneesStayQuickForALargeOffice` (85 members)
- Permission matrix and cross-tenant catalogues (reads are not audited).

## Size and order

About one day: two read endpoints in `WorkOwnershipController`, a query in `WorkOwnershipStore`, tests. No migration.
Build after UX-01, before the production assign dialog (frontend plan step 1).
