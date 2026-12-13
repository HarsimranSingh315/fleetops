# Production workspace — implementation plan (draft for review)

- **Status:** plan only. Nothing here is built. **UX-01 carrier validation is the gate**: no screen moves from
  prototype to production until at least 2 real users from the design partner finish 4 of 5 key tasks without help.
- **Issue / tracker:** #94 (P1 after A4.1 and A4.2). Prototypes v1–v6: #104 (synthetic, not production).
- **How the first two screens are built:** [frontend-workspace-implementation.md](frontend-workspace-implementation.md).
- **Rules:** existing APIs and the production permission matrix only (`docs/engineering/permission-matrix.md`);
  no tax rules or commercial terms invented; no invoice issuance before A-14 is confirmed; synthetic data until
  COM-01 to COM-04; WCAG 2.2 AA (UX-03); every state designed (UX-04); time zone and currency always shown (UX-06).

## 1. The questions the first screen must answer

A dispatcher or accountant opening FleetOps should see at once:

| Question | Answered by (today's API) | Gap |
| --- | --- | --- |
| Which loads need my attention? | `GET /api/v1/loads`, `GET /api/v1/billing/readiness` (blockers with responsible roles and permitted actions) | One cross-load "action required" read (G-1) |
| Which trucks are available? | `GET /api/v1/resources/availability` | None for the first version |
| Which deliveries are missing paperwork? | Readiness `POD_MISSING`, `REQUIRED_DOCUMENT_MISSING`, `CHARGE_EVIDENCE_MISSING` (after #148) | None |
| How much revenue is blocked? | Readiness `amounts` per currency (approved and pending), per load and per page | Totals by blocker kind (G-2, optional) |
| Who is responsible for each issue? | `responsibleRoles` per check; `responsibleMembershipId` per problem | A named person for non-problem blockers (G-3, decision) |
| What can I do right now? | `permittedActions` per check, per charge and per problem (same rules as the commands) | None |

## 2. Screens, in build order

Each screen lists its APIs, the permission that shows it, and what must be validated in UX-01 first.

1. **Action required (home).** A list grouped by what to do (upload a document, approve a charge, resolve or
   release a hold, fix customer terms), each row naming the load, the blocker, the responsible role or person, the
   blocked amount with currency, and the buttons the caller may use (`permittedActions` only; never show a button
   the API would refuse). APIs: readiness, loads, problems. Needs G-1 for organizations with many loads.
   Validate: grouping, wording of each blocker, what counts as "mine".
2. **Dispatch board.** Existing `/dispatch` page grows into the board: status columns or a dense table (UX-08), assign
   (`POST /loads/{id}/assignment`), dispatch, stop events, availability. Validate: table vs columns; which
   columns; saved views.
3. **Load 360.** One load: stops and events with time zones, assignment, documents with versions, charges with
   per-charge actions and history, problems with history, readiness checks. All APIs exist. Validate: the order of
   sections; what a dispatcher vs an accountant needs first.
4. **Document centre.** Upload (dispatch: `POST /loads/{id}/documents`; accounting: `POST /loads/{id}/receipts`),
   versions, download, missing-document list from readiness. HEIC stays off (#123). Error recovery for blocked
   files (422), scanner down (503), wrong type (400) with plain next steps (UX-05). Validate: upload on a phone in the
   yard; naming of document types.
5. **Billing readiness.** Today's readiness API as a dense table with filters by blocker, customer, currency, age
   since delivery; drill into Load 360. Labels say "Clear of known blockers", never "Ready to invoice", while tax
   is unknown. Validate: which blockers accounting acts on first.
6. **Problems and disputes.** Open, edit, resolve, cancel; release hold for owner and manager only, never by the
   person who set it (A4.1). Show "resolved — waiting for financial release" plainly. History panel. Validate: problem
   types and priorities (ADR-0025); who releases.
7. **Revenue recovery.** Missed accessorials (detention, layover, lumper) from stop events and charges; ageing.
   **Blocked:** ageing needs invoices (A5, after A-14); detention needs validated detention terms. First version
   shows only "delivered, no line haul approved" and "lumper without receipt" from readiness. Validate: what a carrier
   calls a missed charge.

## 3. Cross-cutting work

- **Responsive:** office screens desktop first (1280 px, usable at 1024); every screen must also work at 390 px
  without horizontal scroll (prototype v5 checked 820 px and 390 px). Driver workspace is separate (v0.3).
- **Keyboard and accessibility:** every action reachable by keyboard with visible focus; status by text plus colour;
  axe checks in Playwright on each screen; Ctrl/Cmd+K search (UX-07) after the first three screens.
- **Error recovery:** each write sends an idempotency key and the expected version; on `409 stale-version` the
  screen reloads the record and keeps the user's input; on network failure the same key is retried, so a double
  submit never creates two records. Messages come from the API's `code`, mapped to plain text in one place.
- **States (UX-04):** loading, empty, error, no permission, stale data and offline for every list and panel.
- **Authorization:** the web app never decides permissions; it shows what `permittedActions` allows and handles
  403 as a normal state.

## 4. API gaps to close before or with the screens

| ID | Gap | Proposal |
| --- | --- | --- |
| G-1 | No cross-load "action required" read | **Done:** `GET /api/v1/work/action-required` (#155, #160) |
| G-2 | Blocked revenue is per load, not by blocker kind | Add totals by blocker code to the readiness page |
| G-3 | Non-problem blockers name roles, not people | **Done:** load owner and per-item assignment (ADR-0026, #161, #163) |
| G-4 | No problems list across loads | **Done** through G-1 |
| G-5 to G-7 | Eligible assignees and names, text search, per-charge actions on the existing charge reads | See [frontend-workspace-implementation.md §4](frontend-workspace-implementation.md#4-real-api-integration) |

Each gap is its own small PR to `main` with tests; none is started before the founder agrees.

## 5. Order of work and gates

1. Done: everything up to #163 and #164 is on main (13 Dec 2026).
2. UX-01 sessions with the design partner on prototype v6 ([testing package](../ux/ux-01-testing-package.md)). Record
   results on #104.
3. Design system tokens and app shell (FND-18) if not complete.
4. Build screens 1 → 6 one PR each, each with Playwright tests, axe checks and a CI link; screen 7 after A5.
5. Real carrier data only after COM-01 to COM-04 and a private CI arrangement (the repository is temporarily
   public).
