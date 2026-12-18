# PB-02 Action Required workspace: what is built, what it uses, what is missing

**Status:** in review (#94). Production screen on the existing API. UX-01 is recorded as the founder's report (#104);
no participant scores or notes are stored. Still pending: ADR-0027 production access, ADR-0028 step 2, invoicing
(A-14), real carrier data (COM-01 to COM-04).

## What a person can do at `/work`

- See open problems on any load (also before delivery) and every delivered load that can't be billed yet: the blocker, the API's explanation, priority, age (since the
  blocker began, or since delivery when that isn't known), who has it or which roles can fix it.
- Switch views: My work, Team queue, Unassigned, Waiting on others, All, with the API's counts.
- Search (load, blocker, customer when allowed), filter (blocker, kind, priority, currency, only what I can fix),
  sort (priority, oldest, load) and page (25 per page). All of it stays in the URL, through opening an item and
  every action.
- Open an item beside the list (a slide-over at 1050 px and below; rows stack at 760 px and below).
- Claim, give back, assign and reassign, with an optional reason. Each sends the item's assignment version and an
  idempotency key, so a change someone else made first is refused, never overwritten. The API writes the history,
  which the panel shows.
- See the money waiting per currency, CAD and USD apart, **only** when the API includes it (`billing.read`).

## Corrections after review (Codex, 17 Dec 2026)

- Panel amounts: approved and pending on their own lines; long amounts wrap inside the panel. Tested at 320, 390,
  768, 1024 and 1350 px with the largest amounts the API accepts (14 digits), checking every element in the panel.
- Explanations no longer name roles ("a manager can reassign it" was wrong for financial items managers can't see).
- The subtitle now says the list includes open problems on any load, not only delivered loads.
- Phones: search stays visible, the other filters fold behind "Filters (n active)", and every view tab stays on screen.

## Permissions (never decided in the browser)

| Shown | Comes from |
| --- | --- |
| The page | `/me` permissions include `loads.view` (the API refuses the list otherwise) |
| Amounts, currency filter, the "waiting to bill" column | The list answer's `financialDetails` and `amounts` (API: `billing.read`) |
| Customer names | The list answer's `customerName` (API: `customers.view`) |
| Next-step buttons | Each item's `permittedActions` |
| Claim / Give back | `/me` permission `work.claim`, the item's `permittedActions` and assignment |
| Assign / Reassign | `/me` permission `work.assign`; who can take it comes from `eligible-assignees` |

`charges.read` is not used here; it stays for charge screens (ADR-0028 step 1).

## API used (all on `main`; no backend change in PB-02)

`GET /api/v1/work/action-required`, `GET /api/v1/work/people`, `GET /api/v1/work/items/{id}/assignment`,
`GET /api/v1/work/items/{id}/eligible-assignees`, `POST /api/v1/work/items/{id}/claim | release | assign`,
`GET /api/v1/me`. Website routes: `POST /api/session/work/{claim|release|assign}`.

## Gaps found (planning only; backend work needs founder approval)

1. **Next steps the website can't do yet.** Approve, reject, withdraw or void a charge; propose the line haul; resolve
   or cancel a problem; release a hold; upload a required document or receipt; set the order's customer; update a
   customer; review or amend terms. The API has all of these. The website needs forms and routes (proposed
   **PB-02b**, no backend change). Until then the panel names the step and says "Not in the website yet"; only
   "Upload the POD" links to an existing screen.
2. **No single-item read.** There is no `GET /work/items/{id}`. When filters hide the selected item, the page finds it
   through its load (`loadId` filter). A problem item's ID holds the problem ID, not the load ID, so a hidden problem
   item can't be shown and the panel says it isn't listed. Proposed: a single-item endpoint with the same
   permission rules as the list.
3. **No organization time zone in `/me`.** The panel shows history times in UTC with "UTC" written. UX-06 wants the
   organization's zone. Proposed: add the organization's IANA zone to `/me`.
4. **No list freshness signal.** The list has no version or "changed since"; stale data is caught only on writes
   (assignment version). The Refresh link reloads. Proposed later: a list version or `ETag`.
5. **The "list couldn't load" state** appears only when the API fails. The browser tests can't make the API fail,
   so that state is not shown in the visual evidence.

## Evidence

CI uploads `frontend-visual-evidence` with every file in `apps/web/e2e/visual-evidence.txt`, checked twice: on the
runner and after downloading the artifact. The work screenshots use the synthetic organization seeded by
`apps/web/e2e/seed-work.mjs` through the API's own commands (CI only; the test sign-in server mints tokens for
synthetic subjects only when `TEST_OIDC_MINT=1`).

## PB-02b.1 charge decisions (18 Dec 2026)

For a charge item (pending charges, evidence missing, line haul missing, currency mismatch), and only for people with
`charges.read`, the panel lists the load's charges: the ones the item names, plus rejected charges nobody has revised
yet. Each shows:

- the API's exact calculation (quantity × unit amount = amount, "calculated by FleetOps"), tax, terms version, who
  entered it, the rejection or void reason, the sole-approver flag, evidence (download through the existing,
  permission-checked route) and the full history;
- "No agreed rate is recorded in FleetOps" (see ADR-0030, proposed);
- the load's totals per currency, approved and waiting, from the API;
- only the decisions the API permits for this person now (`permittedActions`): Approve, Reject (the API's reasons,
  "Other" with an explanation), Change amount (pending, `update_charge`), Withdraw, Void (reason required).
  A rejected charge can be revised into a new charge (`charges.propose`, `revisesChargeId`); the API checks it.
- Approving one's own charge under the sole-approver exception asks for the reason (up to 200 characters) only when
  the API says this approval is one's own (`selfApproval`).

Every form sends the charge's version and an idempotency key; the button can't be pressed twice while saving. A
refused form keeps what was typed (two minutes, httpOnly cookie on `/work`) and reopens. "… and open next" goes to
the next item in the same list, keeping search, filters and sort. When a decision resolves the item, the panel says
so instead of "no longer listed"; when someone decided first, it says that.

Still not in the website (API exists; later slices): entering a new charge from scratch (`propose_charge` when no
rejected charge exists), confirming a possible duplicate (`confirmDuplicate`), and choosing new evidence when
revising (a revision keeps the original's evidence).
