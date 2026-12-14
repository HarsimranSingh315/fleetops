# ADR-0027: `billing.blockers.read` — managers see billing blockers without the money

- **Status:** **Proposed** (13 Dec 2026). Codex recommends approval in principle for prototype testing, with
  production approval after carrier feedback. **Not approved by the founder. Not implemented.** To be compared with
  real managers in UX-01 ([testing package](../ux/ux-01-testing-package.md), manager comparison).
- **Depends on:** [ADR-0028](0028-financial-read-authorization.md) for charge reads and financial documents (see
  "Limits" below).
- **Issue:** #104 (UX-01), #153 (work ownership), tracker #94

## Context

Under ADR-0026 a manager has `work.assign` but not `billing.read`. Since #163, a person can only assign an item they
can see, and billing items need `billing.read`. So today **only owner and admin can hand a billing blocker (for
example "charges pending") to someone else.** A carrier's operations manager, who usually runs the office, can't
route that work, and the UX-01 Session B has to use the owner account for the reassign task.

Giving managers `billing.read` would fix routing but also show every charge amount, the revenue at risk and the
charge list. The founder has kept money away from managers so far.

What a manager can already see today (checked on main, ad20d4a): the board, problems and billing holds (and release
holds set by someone else), customers read-only (`customers.view`: contact details, billing currency, payment terms
in days, required documents), and order terms (the same fields, no rates). A manager can't read charges (no
`charges.propose`), but **can download rate confirmations and receipts** through the documents endpoints
(`loads.view`); see [financial-visibility.md](../engineering/financial-visibility.md), finding FV-2.

## Proposal

1. **New permission `billing.blockers.read`:** "see that a load has a billing blocker and what kind, without any
   amount". Proposed for **manager** by default. Owner, admin and accounting don't need it: `billing.read` already
   includes everything it shows.
2. **What it shows.** On `GET /api/v1/work/action-required`, with `billing.blockers.read` and without
   `billing.read`, a person sees the billing items too (charges pending, line haul missing, currency mismatch, charge
   needs a receipt, terms need review, customer details incomplete), with:
   - `amounts`: **null** (not an empty list, so the screen can tell "hidden" from "none");
   - `references.chargeIds`: **empty**;
   - page `blocked` (revenue at risk): **null**; `financialDetails`: **false**;
   - `explanation`, `code`, `priority`, age, load, customer name, responsibility and views: as for everyone (the
     explanation texts contain no amounts; checked on main).
3. **What it never gives.** No charge list, no charge amounts, no customer rates, no revenue at risk, no approval,
   no commercial terms changes, no invoices. `GET /loads/{id}/billing-readiness` and every charge endpoint stay on
   `billing.read`. `permittedActions` are computed from the person's own permissions as today, so a manager gets no
   action buttons on these items.
4. **Assigning.** A manager with `billing.blockers.read` can see the item, so `work.assign` works on it (assign,
   reassign, unassign, history). The recipient rule from #163 is unchanged: the recipient must be able to act on that
   item themselves (for example accounting, not the person who proposed the charge). Claiming still needs the
   claimer to be able to act now, so a manager can't claim a billing item.
5. **Assignment history: reasons protected on the server.** On billing items, `GET /work/items/{id}/assignment`
   returns each reason only to people with `billing.read` and to the person who wrote it. Everyone else who can see
   the item gets the change, person and time, with `reason: null` and `reasonHidden: true`. The rule is in
   `WorkOwnership.assignment()`, so no screen can leak it. Operational items keep today's rule. The assign dialog
   still says "Don't write amounts here".
6. **Separation of duties** is unchanged: the person who set a hold can't release it; nobody approves their own
   charge; assignment never grants a permission.

## Limits (what this ADR alone does not hide)

- **Financial documents.** Managers can download rate confirmations and receipts today. "Rates stay hidden from
  managers" is only true once ADR-0028 step 2 removes `documents.financial.read` from managers. Decide both together.
- **Problem text.** A problem's summary or resolution may mention an amount; it stays visible to who sees the problem
  (ADR-0028, decision 3).

## Options considered

| Option | Manager can route billing work | Manager sees amounts | Notes |
| --- | --- | --- | --- |
| A. Keep today's model | No | No | Only owner/admin route billing work; may not fit a carrier where the manager runs the office |
| B. Give managers `billing.read` | Yes | **Yes** (all charges, revenue at risk) | Simple, but against the founder's line on money |
| **C. `billing.blockers.read` (this proposal)** | **Yes** | **No** | One new permission; redaction in one place (`ActionRequired`) |
| D. Per-person grants ("this manager may see billing") | Depends | Owner decides | Needs a per-member permission model that doesn't exist (roles only today). Later, if carriers ask |

Today an owner who wants a manager to see everything can add the accounting role to that membership, but that also
grants approving charges. A "see the money, approve nothing" grant is option D, not part of this proposal.

## If approved: what changes (one small PR, after UX-01 findings)

- `Permission.BILLING_BLOCKERS_READ`; `RolePermissions`: manager.
- `ActionRequired.visible(...)` and `build(...)`: billing codes need `billing.read` **or** `billing.blockers.read`;
  redaction as in point 2 when only the second is held.
- Tests (named for the traceability check): `SEC06_blockersOnlyViewerSeesBillingItemsWithoutAmounts`,
  `SEC06_blockersOnlyViewerGetsNoTotalsChargeIdsOrReadiness`,
  `SEC06_billingItemReasonsAreHiddenFromBlockersOnlyViewersExceptTheirAuthor`,
  `FIN02_managerAssignsABillingBlockerOnlyToSomeoneWhoCanAct`,
  `FIN02_managerCannotClaimOrActOnABillingBlocker`; the permission matrix, cross-tenant and audit catalogues;
  `docs/engineering/permission-matrix.md`; `traceability.csv`.
- No migration (permissions live in code).

## Founder decisions needed

1. Approve option C (in principle now, for prototype testing; for production after carrier feedback), or keep A, or
   choose B.
2. If C: manager by default (proposed), or only when the owner turns it on (needs option D first)?
3. Together with ADR-0028 decision 2: should managers keep access to rate confirmations and receipts?
4. May a blockers-only viewer filter the list by currency? Proposed **yes**: a currency code is not an amount, and
   the order's billing currency is already visible through `customers.view`.

## Consequences

- Managers can run the whole queue without seeing money.
- One more permission to test; the redaction must stay in one place so a later endpoint can't leak amounts by
  accident (the tests above check the JSON fields, not only the screen).
- If UX-01 shows managers need amounts to decide who gets the work, this proposal is not enough; record it and
  return to option B or D.
