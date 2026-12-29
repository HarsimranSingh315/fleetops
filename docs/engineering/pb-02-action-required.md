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
- Money (second review, 18 Dec): an amount is one unit that never breaks inside ("USD 1,111,111,110,111.10"); the
  words around it wrap between units. At 320 px decimals no longer split off, and at 390 px the summary bar is no
  longer clipped. A test checks every amount in the workspace (summary bar, table, panel) at 320, 390, 768 and
  1350 px: one line each, never cut off by its box.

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
- "No agreed rate is recorded for this charge." (ADR-0030 is proposed; engineering references stay off the screen);
- the load's totals per currency, approved and waiting, from the API;
- only the decisions the API permits for this person now (`permittedActions`): Approve, Reject (the API's reasons,
  "Other" with an explanation), Change amount (pending, `update_charge`), Withdraw, Void (reason required).
  A rejected charge can be revised into a new charge (`charges.propose`, `revisesChargeId`); the API checks it.
- Approving one's own charge under the sole-approver exception asks for the reason (up to 200 characters) only when
  the API says this approval is one's own (`selfApproval`).

Every form sends the charge's version and an idempotency key; the button can't be pressed twice while saving. A
refused form keeps what was typed (two minutes, httpOnly cookie) and reopens. When a decision resolves the item, the panel says
so instead of "no longer listed"; when someone decided first, it says that.

Still not in the website (API exists; later slices): entering a new charge from scratch (`propose_charge` when no
rejected charge exists), confirming a possible duplicate (`confirmDuplicate`), and choosing new evidence when
revising (a revision keeps the original's evidence).

### Corrections after review (Codex, 18 Dec 2026)

- **No charge is hidden.** Charges are shown ten at a time with "Show N more of M" and a count ("showing 10 of 50"),
  up to 200 on one page. The selected blocker's charges come first, then pending ones, then rejected charges nobody
  revised, then the rest. Each page makes one list read, one detail read per shown charge and one terms read.
- **A load-level charge page** (`/charges/{loadId}`, `charges.read`) lists every charge on the load, independent of
  Action Required. It is linked from each dispatch-board row and from the panel. So a rejected detention stays
  reachable after the line haul is approved and no charge blocker is left. It uses the existing charge APIs only.
- **Terms are never adopted silently.** Change amount and revise send the terms version shown on screen. If the
  order's terms changed meanwhile, the API refuses (`stale-terms`), nothing is saved, the typed values are kept and
  the new version is shown for review.
- **Opening the next charge** is a checkbox under Approve and Reject (checked by default, naming the next item). The
  next item is the next one in the same list whose permitted actions include a decision, crossing the page boundary;
  search, filters and sort are kept; when there is none, the checkbox is not shown. The next charge is only opened,
  never approved.
- **Screen:** one button per decision; evidence in its own box straight under the amount; "This charge" vs "All
  charges on this load"; no ADR numbers; a wider desktop panel (up to 620 px) that stays in view while the list scrolls.
- **Browser tests** (`e2e/charges.spec.ts`, synthetic loads SYN-W201 to W212 and the one-person carrier SYN-S301):
  9, 20 and 50 charges; rejected-detention recovery from the board; terms changed while editing; next charge kept
  unapproved; change amount, withdraw and void with a reason; the sole-approver exception off, then on with the
  required reason; a resent decision is applied once.
- **Not yet covered by browser tests:** organization switching and a role change while a form is open, failed
  requests other than stale terms (the API refuses them; the existing UX-05 tests cover a failed save), and an
  expired session. The charge route now checks the session before anything else and sends the person to sign in.
  But in CI, after Playwright cleared every cookie (and listed none), an approval sent from the open page was still
  applied. The server only reads the session from the cookie, so this points at the test harness (a cookie
  Playwright neither lists nor clears). **Resolved (#94 follow-up):** CI 50589261167 showed Playwright listing no
  cookies after clearing while Chromium still sent `__fleetops_session`, so that approval came from a still
  signed-in browser, not a server gap. Now covered without that quirk: a session ended on the server (sign out on
  every device) saves nothing from a page left open, and the same decision form sent from a client with no cookies is
  redirected to sign-in and saves nothing.

### Charge management (separate PR after #190)

On the load's charge page (`/charges/{loadId}`), people with `charges.propose` can now enter charges. This uses the
existing charge API only, with no API or database change.

- **Add a charge:** type, quantity and unit amount (FleetOps calculates the amount), taxable, description (required
  for "Other"). It is entered in the order's billing currency and against the order's current terms version, so a
  terms change meanwhile is refused (`stale-terms`), never adopted.
- **Evidence:** a stop for detention, layover, lumper and extra stop; for detention and layover, the period is the
  stop's recorded arrival and departure, read from the API (the website never converts time zones). A reference, and
  a document already on the load. Only documents that fit the charge type are offered (a lumper charge only a lumper
  receipt; "Other" only a receipt or scale ticket, and it needs one); the API checks again (`evidence-wrong-type`).
- **Possible duplicates:** when the API answers `possible-duplicate`, nothing is saved; the page shows the matching
  charges and keeps what was typed. The person can enter it anyway only by ticking "This is a separate charge" and
  giving a reason; the API keeps the reason with the charge.
- **Revise and change:** on the load page, a revision or change can keep, remove or replace the evidence document
  (fitting documents only) and change the reference. The stop and period stay as they were. In the Action Required
  panel, evidence is kept as it is.
- **Totals** come from the API after every action.

Not in this PR: uploading a new receipt from the charge form (PB-02b.3, documents and evidence); typing a period by
hand (needs the API to read local times); "agreed" totals (ADR-0030, pending).

### Refused forms stay with their own load and tab (#191 review)

A refused charge form's typed values are kept for two minutes so the person doesn't retype them. Each refusal now
has its own cookie, named by a random token the redirect carries (`?kept=`), holding the load it belongs to. A page
restores only the cookie its own URL names, and only for its own load, so two tabs on two loads never fill each
other's forms. A successful retry clears that refusal's values.

## PB-02b.2 problems and billing holds

Frontend only, on the existing problems API (WF-04 A4, #142, #145). No API, database or permission change.

- **Where:** a problems page per load (`/problems/{loadId}`, linked from each dispatch-board row and from the panel),
  and a problem section in the Action Required panel for problem and billing-hold items.
- **Report a problem** (`problems.manage`): type, priority, the billing impact chosen explicitly ("Hold billing" or
  "Doesn't affect billing"; no default), the responsible person (an active member), a summary and an optional
  evidence document of the load.
- **Change** an open problem: priority, responsible person, summary, evidence; billing can go from none to hold here.
  Going from hold back to none is never a change: it is the release.
- **Resolve** (with how it was resolved) or **cancel** (with a reason) an open problem. Neither ends a billing hold:
  the card then says billing stays on hold until it is released.
- **Release a billing hold** (`billing.hold_release`: owner, manager) with a reason, on an open or closed problem,
  never by the person who set the hold; that person sees why the release isn't offered.
- **History:** every version (status, priority, billing impact, who, when, resolution or reason) from the API.
- **States:** a loading message while the page reads, "No problems are recorded on this load" when empty, an error
  with "Try again" when the list can't be read, and a success message after each command.
- **Refusals** keep what was typed for two minutes in a cookie of their own, tied to the load and named in the URL
  (the #191 review rule). When someone else changed the problem first, only the person's summary text is kept; the
  other fields show the latest version, so saving again never undoes the other change.

## PB-02b.3 documents and evidence

Frontend only, on the existing documents API (DOC-01, DOC-02, DOC-04, DOC-07; ADR-0020, ADR-0021, ADR-0028). No API,
database or permission change.

- **Where:** a Documents section on each load's charges page and problems page.
- **Upload:** drop a file in the box or choose one (on a phone the chooser offers the camera and photos), choose the
  kind of document, and upload with a progress bar. People with dispatch permissions use `/documents` (any type);
  accounting uses `/receipts` (receipt types only); a manager sees and downloads but doesn't upload. The API reads the
  real type from the content, scans it and stores it as the next version of its type.
- **Checks before sending:** empty, over 20 MB, or not a PDF, JPEG or PNG is refused in the browser; nothing is sent.
- **Failures:** a blocked or refused file, or a broken connection, saves nothing and leaves the load's documents and
  every charge's and problem's evidence as they were. "Retry upload" sends the same file with the same idempotency
  key, so it's stored once; choosing another file uses a new key.
- **Versions and replacement:** each type shows its latest version and its earlier versions; "Replace with a new
  version" opens the upload for that type. Earlier versions stay (DOC-04).
- **Preview:** the details (type, file name, size, version, upload time in the organization's zone, fingerprint) and
  a download. The content is not rendered inside FleetOps until safe processing exists (DOC-03, ADR-0021). Financial
  documents hide file name and fingerprint from roles without `documents.financial.read` (the API hides them).
- **Evidence:** after an upload, the page opens "Add a charge" (charges page) or "Report a problem" (problems page)
  with the new document chosen as evidence, when it fits the charge type. The page updates in place, so everything
  already typed in those forms stays; the new document is chosen only when no evidence is chosen yet (#194 review).
- **Order terms that change meanwhile are never adopted silently (#195 review).** The new-charge form keeps the terms
  version and currency it was opened with. When an upload brings newer ones, the form shows what changed and uses them
  only when the person says so; a charge sent before that is refused by the API (`stale-terms`) and saves nothing.
  Amounts are never converted, and the form says so when the currency is another one than it was started in.
- **While a file is sending** the kind of document, the file chooser and the drop area are locked.
- **Without JavaScript** the upload still posts and the page shows the outcome.
- The API's document list doesn't say who uploaded a file, so the page doesn't show it; the API's audit history
  records it.
