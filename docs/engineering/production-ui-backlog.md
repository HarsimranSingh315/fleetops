# Production backlog after UX-01 (planning only)

**Status:** proposal, 15 Dec 2026 (#94, #104). **Nothing here is approved to start.** Production screens and new
backend features wait until UX-01 passes (two real carrier employees each finish at least 4 of 5 tasks without help)
and the founder authorizes the work. UX-01 findings may reorder or remove items. ADR-0027 (production access) and
ADR-0028 step 2 stay pending. Invoicing stays blocked until A-14. Real carrier data waits for COM-01 to COM-04.

Visual reference: [design-reference.md](../ux/design-reference.md). Component and gap detail:
[dispatch-desk-component-map.md](../ux/dispatch-desk-component-map.md). Architecture: ADR-0029 and
[frontend-workspace-implementation.md](frontend-workspace-implementation.md).

Facts below were checked on `main` (e340406) on 15 Dec 2026. "Website route" means a handler under
`apps/web/src/app/api/session/`; the browser never calls the API (ADR-014). Requirement IDs are added from SRS v2.4
when each item becomes an issue; none are invented here.

## Summary

| # | Feature | Reuses today | Backend needed | Gate besides UX-01 | Earliest |
| --- | --- | --- | --- | --- | --- |
| PB-01 | App shell and design system | `/me` permissions (G-8), nav layout | None | Token change approval | 1st |
| PB-02 | Action Required | `/work/action-required`, claim/release/assign, readiness, charges, problems | Website routes only | ADR-0027 for free-text reasons | 1st |
| PB-03 | Dispatch board | `/loads`, assign, dispatch, stop events, availability, existing dispatch page | Load list contract (customer, search, paging, counts) | — | 2nd |
| PB-04 | Load 360 | `/loads/{id}`, documents, problems, charges, owner, terms | Activity feed | ADR-0028 step 2 for amounts | 2nd |
| PB-05 | Appointment and ETA | Actual arrival/departure already stored | **New**: appointment, ETA, changes with reason | Carrier input on who may change times | 3rd |
| PB-06 | Resource availability timeline | `/resources/availability` | Busy periods per driver and truck | — | 4th |
| PB-07 | Shift handover | Action Required, claims | **New**: notes | Notes access and retention decision | 5th |
| PB-08 | Revenue recovery | Charges (detention, layover, lumper, TONU…), approvals, readiness | Detention suggestions need PB-05 | A-14 for anything that invoices | 6th |
| PB-09 | Driver mobile workspace | Document upload pipeline, stop events | Driver ↔ person link, driver permissions | ADR, COM-01 to COM-04 | 7th |
| PB-10 | Cross-border readiness | None | **New**: border data model | XB-01, INT-01/INT-02, ADR | 8th |

**Reuse first:** PB-01, PB-02 and most of PB-03 and PB-04 can be built on endpoints that already exist. PB-05, PB-07,
PB-09 and PB-10 need new contracts. PB-06 and PB-08 extend what exists.

## Rules for every item

- Server components read through `fleetops-api.ts`; writes go through website routes; every action button comes from
  the API's `permittedActions` or the caller's `/me` permissions. **The browser never decides who may do what**; the
  API still checks every call. Another tenant's record is a 404.
- Tokens and patterns from the design reference; no inline styles or handlers (CSP).
- Each feature ships with: unit tests for components (accessible name and states), API integration tests named
  `<ReqID>_<behaviour>` (Testcontainers PostgreSQL), tenant-isolation and authorization tests for any new endpoint,
  Playwright checks at 1350 × 950, 1024 × 768 and 390 × 844 (no page overflow, focus order, Esc and focus return),
  an axe scan, and a traceability row.
- Synthetic data only until COM-01 to COM-04.

---

## PB-01 · App shell and design system

- **Goal:** the navy shell, navigation, page heading and shared components from the Dispatch Desk.
- **Existing:** `(app)/layout.tsx`, `nav-link.tsx`, `GET /api/v1/me` (membership ID and effective permissions,
  reads-only when the organization is not active).
- **Missing contracts:** none. Decision needed: which nav items each permission set sees (e.g. Billing needs
  `billing.read`).
- **Dependencies:** founder approval of the token mapping in the design reference (including the field-border fix).
- **Permissions:** nav visibility from `/me.permissions`; never used to authorize.
- **Acceptance:** shell matches the reference at the three sizes; current page has `aria-current`; nav scrolls at
  ≤ 760 px; suspended organization shows read-only nav; component library (button, dialog, toast, tabs, table row,
  tag, notice, money, date-time with zone) used by every later screen.
- **Tests:** component tests; Playwright layout and keyboard; axe; visual comparison with the reference shell.

## PB-02 · Action Required

- **Goal:** one list of what blocks billing and who owns it (the screen tested in UX-01).
- **Existing:** `GET /work/action-required` (codes, `q`, per-item `permittedActions`, assignment, blocked amounts per
  currency), `POST /work/items/{id}/claim | release | assign`, `GET /work/items/{id}/eligible-assignees`,
  `GET /work/people`, `GET /billing/readiness`, charges approve/reject/void/withdraw, problems resolve/cancel/
  release-hold.
- **Missing contracts:** website routes for claim, release, assign and the charge and problem actions (thin proxies,
  no new API).
- **Dependencies:** UX-01 findings; ADR-0027 production decision for who sees free-text reasons.
- **Permissions:** `work.claim`, `work.assign`, `charges.approve`, `problems.manage`, `billing.hold_release`, as given
  per item by `permittedActions`; amounts follow `charges.read` (ADR-0028 step 1).
- **Acceptance:** each UX-01 task that passed works in production with the same wording; amounts never summed across
  currencies; a second person approves a charge (self-approval blocked, shown as a reason); stale item → clear message
  and refresh.
- **Tests:** route-handler tests (CSRF/origin, error mapping to RFC 9457); Playwright for claim → resolve → disappears;
  two-user race (conflict message).

## PB-03 · Dispatch board

- **Goal:** the Dispatch Desk list: tabs, search, filters, density, export, selection with the slide-over.
- **Existing:** `GET /loads` (status, stops with actual `arrivedAt`/`departedAt` and outside-window flags,
  assignment with driver and truck, next event), `POST /loads/{id}/assignment`, `/dispatch`,
  `/stops/{stopId}/events`, `GET /resources/availability`; website routes `assignments/create`, `loads/dispatch`,
  `loads/event`; the current `dispatch/page.tsx` with assign, event and POD panels.
- **Missing contracts:** customer name and billing currency on each list row; server-side search, filters, sort,
  paging and tab counts; "at risk" needs PB-05.
- **Dependencies:** PB-01; a small API change for the list contract (backend restart needs founder approval).
- **Permissions:** `loads.view` to see; `loads.assign`, `loads.dispatch` for actions; `orders.create` for New load.
- **Acceptance:** next stop follows the lifecycle (first stop not departed); actual times are never replaced by
  estimates; ↑/↓, Enter, Esc, `/` work; 500 synthetic loads page and search under the agreed time; CSV export only of
  visible fields with the formula-injection guard.
- **Tests:** list query-count test (fixed number of queries per page, like DSP-11); tenant isolation on the new list;
  Playwright layout and keyboard; regression checks R1 and R2 ported from the preview.

## PB-04 · Load 360

- **Goal:** everything about one load: stops, documents, charges, problems, owner, activity.
- **Existing:** `GET /loads/{id}`, `GET/POST /loads/{id}/documents` (and `/receipts`), document download,
  `GET /documents/pods`, `GET/POST /loads/{id}/problems`, charges endpoints, `GET/PUT /loads/{id}/owner`,
  `GET /orders/{id}/terms`, `GET /orders/{id}/customer`.
- **Missing contracts:** one activity feed per load (stop events, assignment, documents, charges, problems, ownership).
- **Dependencies:** PB-03; ADR-0028 step 2 for who reads amounts and financial documents.
- **Permissions:** `loads.view`; `documents.financial.read` for financial documents; `charges.read` for amounts.
- **Acceptance:** required documents come from order terms, not a fixed list; upload goes through the existing scan
  pipeline; every activity entry shows who, what and when in the facility zone.
- **Tests:** activity feed integration tests including another tenant's load (404) and hidden financial entries.

## PB-05 · Appointment and ETA management

- **Goal:** appointment and estimated arrival per stop, changed with a reason, and "late" and "at risk" computed on
  the server.
- **Existing:** actual arrival and departure per stop; assignment window; outside-window flags.
- **Missing contracts (new):** appointment (start/end) and ETA per stop, with history (who, when, old → new, reason);
  a rule for "at risk" (server-side); events for PB-08 detention. New migration, idempotency (CR-14), state rules (CR-15).
- **Dependencies:** carrier input on who may change appointments and ETAs; an ADR for the timestamp model.
- **Permissions:** proposed `loads.schedule` (new); dispatchers and managers by default, to be confirmed.
- **Acceptance:** four times kept apart (appointment, estimate, actual arrival, actual departure); arrival clears the
  estimate; a change needs a reason; times stored UTC, shown in the facility zone with its name; overnight loads
  correct.
- **Tests:** domain tests for the at-risk rule and time zones (DST change dates); API tests; authorization and tenant
  tests; Playwright "Edit times" scenario A from the preview.

## PB-06 · Resource availability timeline

- **Goal:** see which drivers and trucks are free, busy or unavailable across the day.
- **Existing:** `GET /resources/availability?start&end` (drivers and trucks with status and reason, organization zone).
- **Missing contracts:** busy periods per resource (which load, from when to when), not only a status for the window.
- **Dependencies:** PB-03; PB-05 for realistic end times.
- **Permissions:** `loads.assign` (same as today's picker).
- **Acceptance:** keyboard-usable timeline with a list fallback at ≤ 760 px; assigning from the timeline uses the
  existing assignment endpoint and its conflict checks.
- **Tests:** query-count test; overlapping assignments; Playwright.

## PB-07 · Shift handover

- **Goal:** notes per load and a summary of everything unresolved, whatever the filters.
- **Existing:** Action Required items, claims and owners (can build the "unresolved" half).
- **Missing contracts (new):** notes (text, author, time, load), with read rules and retention; a summary endpoint or
  a server-built page.
- **Dependencies:** decision on who may read notes (same care as ADR-0027 free-text reasons) and how long notes are
  kept; carrier input from UX-01 on handover habits.
- **Permissions:** proposed `notes.write`, `notes.read` (new).
- **Acceptance:** a claimed load filtered out of the list still appears in the summary (scenario C); notes are
  plain text, length-limited, never logged in full.
- **Tests:** API tests incl. tenant isolation and log redaction; Playwright scenario C.

## PB-08 · Revenue recovery

- **Goal:** find money that should be billed and is not: detention, layover, lumper, TONU; missing documents that
  block billing.
- **Existing:** charge types `detention`, `layover`, `lumper`, `tonu`, `fuel_surcharge`, `other` (and receipt types);
  propose, approve, reject, void, withdraw with separation of duties; billing readiness and blocked amounts.
- **Missing contracts:** detention suggestions from appointment vs actual times (needs PB-05) and the customer's
  free time (order terms); a "possible revenue" view per currency.
- **Dependencies:** PB-05; carrier input on detention terms (#117, #121 pending); **no invoice creation until A-14**.
- **Permissions:** `charges.propose`, `charges.approve`, `charges.read`.
- **Acceptance:** suggestions are proposals a person must confirm; never auto-approved; amounts per currency only.
- **Tests:** domain tests for detention calculation across zones; approval rules; Playwright.

## PB-09 · Driver mobile workspace

- **Goal:** a driver sees today's load, records arrival and departure, and uploads the POD from a phone (mobile web).
- **Existing:** document upload pipeline (scan, versions, audit), stop events, the `driver` role (today it has only
  profile and leave permissions).
- **Missing contracts (new):** link between a driver resource and a person's membership; "my loads" endpoint;
  driver permissions limited to their own loads.
- **Dependencies:** ADR (driver access model); COM-01 to COM-04 before any real driver uses it; carrier input.
- **Permissions:** proposed `loads.view_own`, `stops.record_own`, `documents.upload_own` (new).
- **Acceptance:** a driver can never see another driver's load or any amounts; works at 390 px with large targets;
  slow or failed upload shows a retry.
- **Tests:** authorization matrix tests (driver vs office roles); tenant tests; Playwright mobile.

## PB-10 · Cross-border readiness

- **Goal:** show what each Canada–US load still needs before the border (data checks only).
- **Existing:** none.
- **Missing contracts (new):** border data model (shipment parties, commodity, crossing point, carrier codes) and
  readiness checks.
- **Dependencies:** XB-01 validation; INT-01/INT-02 before any filing-provider integration; ADR. FleetOps is never
  described as a certified customs filing system.
- **Permissions:** proposed `border.view`, `border.manage` (new).
- **Acceptance:** readiness shows missing items in plain words; nothing is filed by FleetOps.
- **Tests:** validation rules; tenant and authorization tests.

## Order and what decides it

1. Run UX-01. Record what testers struggled with.
2. PB-01 and PB-02 (mostly existing API).
3. PB-03 and PB-04 (small list and activity contracts).
4. PB-05, then PB-06 and PB-08 (they depend on appointment times).
5. PB-07 after the notes decision.
6. PB-09 and PB-10 after their ADRs and gates.

UX-01 results can change this order. Each item becomes its own issue and pull request; no stacking.
