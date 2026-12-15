# Dispatch Desk: design preview and component map

**Status:** design preview only (15 Dec 2026). Not production code. Not validated with carrier staff.
Issue #104 (UX-01), tracker #94.

Production screens still wait for UX-01: two real carrier employees each finish at least 4 of 5 tasks without
help, and the founder authorizes production work. Prototype v6 and its testing package are unchanged and remain
what carriers test. ADR-0027 production access and ADR-0028 step 2 stay pending. No invoicing until A-14.

## What is here

| File | What it is |
| --- | --- |
| `prototypes/dispatch-desk-preview/reference.html` | The founder's visual reference, unchanged (source snapshot a6f637d9, SHA-256 `18afbd00…a16a8c`, checked). Uses inline scripts, so it would not run under our CSP. |
| `prototypes/dispatch-desk-preview/index.html`, `desk.css`, `desk.js` | The candidate: the same design, CSP-safe (no inline handlers or style attributes; one external script and stylesheet; a strict CSP meta tag), split into the components below, with focus management added. |
| `prototypes/dispatch-desk-preview/checks.mjs` | The Playwright checks used below (scenarios, keyboard, layout at three sizes, accessibility markers, CSP). |

Open the candidate through a local web server so the CSP applies: `python3 -m http.server 8765 -d docs/ux/prototypes/dispatch-desk-preview`, then `http://127.0.0.1:8765/`.
All data is fictional and lives in the page; nothing is sent anywhere. Refresh resets it.

## Results (run 15 Dec 2026, Chromium, `checks.mjs`)

| Check | Reference | Candidate |
| --- | --- | --- |
| A: L-2055 is 38 min late; set appointment to 13:30 with a reason; estimate stays 13:23, alert clears, At risk 3 → 2 | Pass | Pass |
| B: Billing, L-2037, Documents, Mark POD received; USD held 1,950.00 → 0.00, CAD stays 3,990.00, tax pending | Pass | Pass |
| C: claim L-2048, add a note, filter it out, Shift summary still lists it with claim and note; refresh resets | Pass | Pass |
| `/` focuses search; ↑/↓ moves selection | Pass | Pass |
| Focus follows the selected row | **Fail** (focus lost on re-render) | Pass |
| No horizontal page overflow at 1350 × 950, 1024 × 768, 390 × 844 | Pass | Pass |
| No clipped buttons or headings in the detail panel or navigation | Pass | Pass |
| Slide-over panel at ≤ 1050 px | Pass | Pass |
| Focus moves into the slide-over; Esc closes it and returns focus to the row | **Fail** | Pass |
| Current page, selected row and selected tab exposed to screen readers | **Fail** | Pass |
| Icon-only buttons have names | Pass | Pass |
| No inline event handlers or style attributes (CSP) | **Fail** | Pass |
| CSP violations or console errors | None | None |
| **Total** | 34 / 44 | 44 / 44 |
| After the corrections: R1 actual vs estimated, R2 next stop (18 checks) | Fail | Pass (62 / 62 in total) |

**Visual comparison.** Screenshots of the board and the selected-load panel at all three sizes, the Exceptions,
Billing and Shift log views at 1350 and 390, and four dialogs (assign, edit times, new load, filters) at 1350 and
390 were compared pixel by pixel. All are identical except one: the Billing view's line-haul amounts use
tabular figures (`font-variant-numeric: tabular-nums`, the reference's own `.money` class), so the digits line
up in a column. That changes a few pixels in that one column and nothing else.

These checks prove the preview behaves and looks like the reference. They prove nothing about whether
dispatchers can use it. Only UX-01 sessions can show that.

## Corrections after review (15 Dec 2026, Codex)

Both bugs were in the reference too; they are fixed in the preview only (`reference.html` unchanged).

1. **An estimate was shown as the actual delivery time.** Each stop now keeps four separate times: appointment,
   estimated arrival, actual arrival, actual departure. Recording a stop event asks for the actual time (it cannot be
   earlier than the previous event); arriving clears the estimate. "Delivered · hh:mm" shows the actual departure.
   This matches the API, which already stores actual arrival and departure per stop.
2. **"Next stop" showed the delivery before pickup was done.** It now follows the stage: Planned and Dispatched show
   the pickup appointment, At pickup shows "Pickup · on site", In transit shows the delivery appointment and ETA,
   At delivery shows "Delivery · on site", Delivered shows the actual completion time. Sorting that column uses the
   same time.

Regression checks R1 (10 checks) and R2 (8 checks) in `checks.mjs` cover both; the reference fails them, the preview
passes. The pickup times of the sample loads are invented (the reference had none) and kept before the 10:30 sample
clock. The demo assumes no load crosses midnight.

Because of these fixes the "Next stop" column and the Stops tab now look different from the reference; the pixel
comparison in the results table above was taken before them.

## Behaviour differences from the reference (on purpose)

- Clicking a load on a narrow screen moves focus into the slide-over, which becomes a modal dialog; the rest of
  the page is inert until Esc or Close. Focus then returns to the load's row.
- ↑/↓ change the selection only when focus is in the list (not while typing in the panel). On narrow screens they
  move the selection without opening the slide-over; Enter opens it.
- Rows use a roving tab stop (only the selected row is in the Tab order); ←/→ move between Stops, Documents and
  Activity.
- The dialogs validate in script (`novalidate`), so every error shows in the same place, read out by screen readers.
- Labels added: "Mark POD received" (not just "Mark received"), "From"/"to" for screen readers on the route
  column, "not a live position" on the route sketch, a polite live region on the load count.

## Component map

"Exists" means an API endpoint on `main` (7426b30b). "Website route" means a same-origin handler under
`apps/web/src/app/api/session/` (the browser never calls the API directly, ADR-014).

| Component | Shows | API today | Gaps (no endpoint invented) |
| --- | --- | --- | --- |
| **AppShell** | Organization, navigation, user, page commands | `GET /api/v1/me` (membership ID and effective permissions, G-8) | Which nav items each permission set sees needs a decision. Permissions only hide UI; the API still authorizes every call. |
| **DispatchBoard** | Tabs with counts, search, filters, density, export, footer | `GET /api/v1/loads` (all loads, no paging) | No server-side search, filter, sort, paging or tab counts for loads (only the action-required list has `q`). No currency on a load. |
| **LoadTable** | Load, customer, origin and destination, driver and truck, status, next stop | `LoadView`: status, order reference, stops with location labels and **actual** `arrivedAt` / `departedAt` (plus outside-window flags), assignment (driver name, truck unit, window), next event. Next stop = first stop not yet departed. | **Customer name is not on the load** (only `GET /orders/{id}/customer`, one call per order). **No delivery appointment and no ETA** on stops; the assignment window is not an appointment. No "late by" or "at risk". |
| **LoadDetail** | Header, route sketch, tabs, follow-up, shift notes | `GET /api/v1/loads/{id}` | **Route sketch has no data source.** Positions are pretend. Needs INT-01/INT-02 (provider location) or must be left out. |
| **StopTimeline** | Status notice, stops, driver and truck, next action, edit times | Assign: `POST /loads/{id}/assignment`, dispatch: `POST /loads/{id}/dispatch`, stop events: `POST /loads/{id}/stops/{stopId}/events`; driver and truck picker: `GET /resources/availability`. Website routes exist (`assignments/create`, `loads/dispatch`, `loads/event`). | **"Edit times" (appointment and ETA with a reason): no endpoint and no data model.** "Border paperwork reviewed": none (waits for XB-01). |
| **Documents** | BOL, rate confirmation, POD status | `GET /loads/{id}/documents`, multipart upload, download; website routes `documents/upload`, `documents/download` | The demo's "Mark received" without a file must not exist in production; receipt means an uploaded, scanned file. Which documents are required comes from order terms (`GET /orders/{id}/terms`), not a fixed list. |
| **Activity** | Events on the load | None as one feed | **No load activity endpoint.** Pieces exist (stop arrive and depart times, work-item assignment history, problems) but nothing merges them. |
| **ExceptionQueue** | Issues by kind, claim and give back | `GET /work/action-required` (codes, `q`, per-item `permittedActions`, assignment); `POST /work/items/{id}/claim`, `/release`, `/assign`; `GET /work/items/{id}/eligible-assignees` | Action Required covers billing blockers and problems, **not operational exceptions** (late, unassigned, border). Claims are per work item, not per load as in the demo. **No website routes yet** for claim, release or assign. |
| **BillingReview** | Delivered loads, blocked or clear, amounts held per currency | `GET /billing/readiness` (checks, amounts per currency, approved and pending); `blocked` amounts on the action-required page | The demo holds **line haul**; the API has **no rate or line haul**, only charges. "Tax pending" has no model. Creating invoices is out of scope until A-14. |
| **ShiftHandoff** | Notes per load, shift summary for all unresolved loads, download | None | **No notes endpoint.** Notes are free text: they need the same care as ADR-0027's protected reasons (who may read them), and a retention rule. The summary could be built from action-required plus notes once both exist. |

Other demo actions: **New load** maps to `POST /api/v1/orders` (reference and stops only); customer is set with
`PUT /orders/{id}/customer` and currency with `POST /orders/{id}/terms`; there is no rate. **Export CSV** can stay
in the browser over rows the user already sees, keeping the formula-injection guard. **Reset demo** has no
production meaning.

## Missing data contracts (to decide before any production screen)

1. Delivery appointment and ETA per stop, with who changed them, when and why (needed for "late", "at risk" and "Edit times").
2. Customer name and billing currency on each load in the list (avoid one call per load).
3. Server-side search, filter, sort, paging and tab counts for loads.
4. Line haul (rate) on the order, in its currency, if Billing review should show it.
5. A load activity feed.
6. Shift notes: storage, permissions, retention.
7. Operational exceptions (late, unassigned, border) in the same queue as billing blockers, or a separate queue.
8. A location source for the route sketch (INT gates), or drop the map.
9. Website routes for claim, release and assign.

Each of these is backend work, which is paused until UX-01 findings are in. This list is for planning, not a request to start.

## Never port into production

The inline scripts; the sample loads, drivers and cities; the lateness, missing-document, border and held-amount
rules; the pretend map positions; "Mark received" without a file; any client-side permission check. In production
the API decides what is late, blocked and allowed (`permittedActions`), and the website only shows it.
