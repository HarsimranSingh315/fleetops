# Production frontend architecture — Private Beta (Action Required workspace)

- **Status:** final architecture for review (v2, 15 Dec 2026; v1 merged in #165). **No production screen is built.** Building starts only after UX-01 passes (at least 2 real
  design-partner users each finish at least 4 of 5 tasks without help; [testing package](../ux/ux-01-testing-package.md))
  and after the founder approves this plan. UX-01 findings may change any part of it.
- **Issue / tracker:** #104 (UX-01), #94. Builds on [production-workspace-plan.md](production-workspace-plan.md) (which
  screens, in which order) and the [screen specification](../ux/action-required-screen.md) (what the screen shows).
  This file says **how** to build the shell, the shared components and the first two screens (Action Required and the
  Load 360 panel), using only API contracts that exist on `main`. The architecture decision is recorded as
  [ADR-0029](../adr/0029-frontend-architecture.md) (Proposed).
- **Not in scope:** invoicing (waits for A-14), real carrier data (COM-01 to COM-04 and a private CI arrangement),
  the driver app, the dispatch timeline.

## 1. Starting point (checked on main, 75a56408)

- `apps/web`: Next.js 16 (App Router), React 19, Tailwind 4, TypeScript 6. Pages are **server components**. The
  browser never calls the API: `src/lib/fleetops-api.ts` calls it on the server with the session's token (ADR-014,
  ADR-0018). Writes are HTML forms that post to same-origin route handlers under `src/app/api/session/*`, which check
  the origin (`src/lib/csrf.ts`), send an idempotency key, then redirect back (post/redirect/get). Side panels open
  through the URL (`/dispatch?assign=<load>`).
- Tests: `node --test` unit tests (`test/`), Playwright end-to-end with a local OIDC test provider and axe checks
  (`e2e/`), all in CI.
- API ready for these screens: `GET /api/v1/work/action-required` (view, code, kind, priority, loadId, actionable,
  currency, sort, page, size, **q** (G-6); items carry `customerName` for callers with `customers.view`), ownership
  commands (`/work/items/{id}/assign|claim|release`, `/loads/{id}/owner`), **`/work/items/{id}/eligible-assignees`
  and `/work/people`** (G-5), documents and receipts upload, charge reads with per-charge **`permittedActions`**
  (G-7) and decisions, problems and hold release, `GET /api/v1/me` (roles per organization).
- Security headers (`src/lib/security-headers.ts`) that constrain the design: `script-src` and `style-src` need this
  request's nonce (**no inline `style=` attributes**; classes only), `font-src 'self'` (**no web-font services**;
  the prototype's Google font can't be used), `connect-src 'self'` (the browser talks only to the website).

## 1a. Application shell and navigation

Extends the existing shell (`src/app/(app)/layout.tsx`, FND-18): top bar with organization switch and person, left
navigation, page in `<main>`, skip link.

- **Navigation items** (rendered only when allowed, section 5): Action required (`/work`, the signed-in home for
  office roles once built), Dispatch board (`/dispatch`), Account. Later screens (Document Centre, Revenue Recovery,
  Resource Timeline) add items in their own PRs; nothing is shown before it exists.
- **Counts in the navigation:** the "Action required" item shows the caller's "My work" count from
  `page.views.mine` of the same request the page already makes; no extra call on other pages in the first version.
- **Organization switch** stays a form post (existing); switching resets the URL state of `/work`.
- **Suspended organization:** read-only banner (existing PLT-05 rule); every action button disabled with the reason.
- Breakpoints: navigation on the left from 1024 px; above the page below that; a menu button below 640 px.

## 1b. Design tokens and component library

- **Visual reference (founder, 15 Dec 2026):** the Dispatch Desk, recorded in
  [design-reference.md](../ux/design-reference.md) with its tokens and the proposed mapping to the `@theme` names below.
- **Tokens:** the existing Tailwind 4 `@theme` tokens in `globals.css` are the source (ink, muted, paper, surface,
  rule, brand, good, bad, warn, nav-current, status colours). The prototype's palette is the same family; the few
  missing values (row stripe, selected row, focus ring, dark-mode set) are added as tokens, never as literal colours
  in components. Contrast checked for WCAG 2.2 AA (4.5:1 text, 3:1 large text and controls).
- **Type:** the existing system font stack for the beta. A brand font is possible only self-hosted under `font-src
  'self'` (Figtree is under the SIL Open Font License); that is a founder choice, not needed for the beta. Numbers use
  tabular figures.
- **Library:** small, in-repo, no UI framework dependency. Components in `src/components/` (no business rules): button
  (primary, secondary, danger; loading state), dialog (native `<dialog>`, focus trap and return), toast (`aria-live`),
  tabs (links with `aria-current`), data row and list, filter chips, select, text field with error, banner (offline,
  stale, failed, suspended), skeleton, empty state, money (amount + currency, never summed across currencies),
  date-time (organization zone with its name), priority badge (text + shape), person name ("You", a name, or "Former
  member" when the API gives none). Each has a unit test of its accessible name and states and is used by an axe check.
- **No inline styles** (CSP); variants are class lists.

## 2. Architecture decision (needs founder approval; record as an ADR when approved)

**Keep the server-first model and add small client components only where the interaction needs them.**

| Concern | Choice | Why |
| --- | --- | --- |
| Reads | Server components call the API through `fleetops-api.ts` | Token stays on the server (ADR-014); one permission source (the API) |
| Screen state | **The URL**: `/work?view=mine&code=CHARGES_PENDING&currency=USD&sort=age&page=2&item=<id>` | Back button, links, refresh and saved filters all work; the server renders exactly what the URL says |
| Writes | Same-origin route handlers under `src/app/api/session/work/*` (one per command), same pattern as today | Origin check, idempotency key, error mapping in one place |
| Interactivity | Client components post with `fetch` and get JSON back, then call `router.refresh()`; without JavaScript the same form posts and redirects | Fast in-place updates with keyboard use; still works without JavaScript |
| Optimistic updates | **None** for money, holds or ownership | The screen shows only what the API saved |
| Live updates | Refresh on window focus and every 60 s while visible; "Updated hh:mm" always shown | No websockets until measured need |

Not chosen: a client-side data library with the browser calling the API (breaks ADR-014); Server Actions (a second
write pattern next to the route handlers, harder to share the origin check and the error mapping).

## 3. Component architecture

```text
src/app/(app)/work/
  page.tsx                  server: reads searchParams, calls getActionRequired(), renders the workspace
  loading.tsx               skeleton rows (loading state)
  error.tsx                 "We couldn't load your actions" + Try again + correlation ID
  _components/
    work-tabs.tsx           server: tabs and counts from page.views (links, aria-current)
    revenue-strip.tsx       server: one line per currency from page.blocked; hidden when null
    filter-bar.tsx          client: kind, priority, currency, sort, "only what I can do" -> URL
    saved-filters.tsx       client: named URL queries, per person and organization (see section 6)
    action-list.tsx         server: rows; empty states by cause (no items / filters / no access)
    action-row.tsx          server: blocker, load, customer, age with its basis, responsible person, amounts
    row-actions.tsx         client: buttons from permittedActions + ownership buttons; opens dialogs
    keyboard.tsx            client: shortcuts (section 8); no effect while typing in a field
    load-360/
      panel.tsx             server: opened by ?item=; load, ownership, blockers, history, documents, charges, problems
      ownership-section.tsx, documents-section.tsx, charges-section.tsx, problems-section.tsx
    dialogs/
      assign-dialog.tsx     people from GET /work/items/{id}/eligible-assignees (eligible, reason, current), reason, unassign
      upload-dialog.tsx     type from the allowed list, file checks before sending, scan progress
      charge-dialog.tsx     approve / reject / withdraw / void / attach receipt
      problem-dialog.tsx    resolve / cancel / release hold (reason required)
src/components/             shared, no business rules:
  dialog.tsx (native <dialog>, focus return), toast.tsx (aria-live), money.tsx (amount + currency, never summed
  across currencies), date-time.tsx (zone name always shown), priority-badge.tsx (text + shape, not colour only),
  state-banner.tsx (offline, stale, failed refresh)
src/lib/work.ts             typed client for the work API: types mirroring ActionRequired.Item and Page, query
                            building from the URL, command calls
src/lib/api-messages.ts     API error code -> plain sentence and next step (one table, unit tested)
```

**Rules for every component**

- Show a button only if the API listed it in `permittedActions`, or it is an ownership button the screen spec allows
  (`work.claim` / `work.assign` from `/me` roles, and the API still decides). Never compute permissions in the web app.
- Amounts only from the API's `amounts`. `null` means "hidden" (no billing access, or ADR-0027 if approved) and shows
  "Amounts hidden", which is different from an empty list.
- Times come from the API in UTC and are shown in the organization's time zone with its name (UX-06).

## 4. Real API integration

| Screen part | Endpoint | Notes |
| --- | --- | --- |
| List, tabs, counts, revenue strip | `GET /api/v1/work/action-required` | Page size 50; URL parameters passed through after validation (allow-list per parameter) |
| Load 360 blockers | Same endpoint with `loadId` | One request; the panel shows only what the caller may see |
| Load facts, stops | `GET /api/v1/loads/{id}` | Existing |
| Ownership | `GET/PUT /api/v1/loads/{id}/owner`, `GET /api/v1/work/items/{id}/assignment` | History shown newest first |
| Claim, give back, assign | `POST /api/v1/work/items/{id}/claim|release|assign` | Idempotency key per dialog opening; `expectedVersion` = `assignmentVersion` from the row |
| Documents | `GET /loads/{id}/documents`, `POST /loads/{id}/documents` or `/receipts` | Upload goes through the web route handler as a stream (existing WF-03 route); 20 MB limit checked before sending |
| Charges | `GET /api/v1/loads/{id}/charges` (list with totals per currency) and `GET /api/v1/loads/{id}/charges/{chargeId}` (one charge with history); each charge has `permittedActions` and `selfApproval` (G-7); decisions `POST .../charges/{id}/approve|reject|withdraw|void`, `PUT .../charges/{id}` | Read with `charges.read` (ADR-0028 step 1; same roles as before). Buttons only from `permittedActions` |
| Search | `q` on action-required (G-6) | 2 to 100 characters; matches reference, blocker, customer name (when visible) |
| Assign dialog | `GET /api/v1/work/items/{id}/eligible-assignees` (G-5) | `eligible`, `reason` (`cannot-see`, `cannot-act`, `set-this-hold`), `current`; fixed query count per request (#172) |
| Names | `GET /api/v1/work/people` (G-5) | Read once per page render; a person who left has no name ("Former member") |
| Problems and holds | `GET /loads/{id}/problems`, `POST .../resolve|cancel|release-hold` | Reason required where the API requires it |

**API gaps**

| ID | Gap | State |
| --- | --- | --- |
| G-5 | Assign dialog people and names | **Built** (#169; performance #172) |
| G-6 | Text search on the list | **Built** (#168) |
| G-7 | Buttons per charge in Load 360 | **Built** (#167), on the existing charge reads |
| G-8 | `/me` gives the caller's **membership ID** and **permissions** per organization | **Built** (G-8 PR): the existing `GET /api/v1/me` memberships gain `membershipId` and `permissions` (reading ones only while suspended). No new endpoint |

ADR-0027 (`billing.blockers.read`) and ADR-0028 (financial read authorization) are separate and need their own
founder decisions. The Load 360 charges section is shown to whoever the API lets read charges; it never hides money
on its own as the only protection.

## 5. Authentication and permission-aware rendering

- Sign-in, session, organization switch: unchanged (ID-2, ADR-0018).
- **One source of permissions: the API.** Navigation and ownership buttons use `permissions` from `/me` (G-8); row and
  charge buttons use the `permittedActions` the API returns; amounts and billing items appear only when the API
  returns them. The web app never contains the role table.
- `/work` is the signed-in home for office roles once built; people without `loads.view` see a plain "no access"
  state, as the dispatch board does today. A 403 or 404 from the API is a normal state, because roles can change
  mid-session.
- A role change or a removed membership is picked up on the next request: the page re-reads `/me` per request
  (`getMe` is cached per request only).
- Every write route handler: same-origin check, signed-in check, idempotency key format check, ID format checks,
  then the API. No names or free text in redirect URLs (existing rule).

## 6. Screens: Action Required and Load 360

- **Default tab:** My work when it has items, otherwise Team queue (spec §2; UX-01 question 1).
- **Rows:** dense table on desktop (one line of facts + one line of explanation), cards only below 640 px.
- **Paging:** server paging (50); counts from `page.views`; keyboard moves across the page only.
- **Search, filters and saved views:** search box and filters write the URL (debounced 300 ms for search; `q` only
  from 2 characters). A saved view is a name plus the URL query, stored in the browser (`localStorage`, key per
  person and organization, read in a `try/catch`; never holds names or amounts, only filter values). Built-in views
  are the tabs. A server-side store comes only if carriers ask to share views (then a proposal, not before).
- **Load 360:** opens beside the list at 1280 px and wider, replaces the list between 640 and 1279 px (Back returns to
  the same row), full screen below 640 px. Its URL (`?item=`) can be shared with a colleague, who sees only what their
  own permissions allow.
- **Uploads:** camera or file picker on phones; HEIC refused with the plain message (#123); progress while scanning.

## 7. Responsive layouts

Breakpoints from the spec: desktop first at 1280 px, usable at 1024, phone at 390. No horizontal scrolling at any
width; tabs scroll inside their own strip; touch targets at least 44 px; the revenue strip collapses to one line per
currency. Checked by Playwright at 1280, 820 and 390 px on every pull request (section 10).

## 8. Accessibility and keyboard navigation

- WCAG 2.2 AA (UX-03). Real elements: tabs are links with `aria-current`, the list is a list of rows with real
  buttons, dialogs use native `<dialog>` with focus moved in and returned to the row on close.
- Status never by colour alone (priority has text and a shape).
- `aria-live="polite"` for saved, failed and "someone else changed this" messages.
- Shortcuts (spec): `1`–`6` tabs, `j`/`k` or arrows to move, `Enter` first permitted action, `o` open Load 360,
  `c` claim, `g` give back, `a` assign, `/` search, `Esc` close, `?` help. Shortcuts are off while typing in a field
  and never trigger an action the row doesn't list. A visible "Keyboard shortcuts" button opens the same help.
- Reduced motion respected; font sizes in `rem`; works at 200% zoom.

## 9. Error recovery and concurrent changes

| Situation | What the person sees | How |
| --- | --- | --- |
| Network error on a write | "We couldn't save that. Nothing changed." The dialog keeps what they typed; **Try again** resends with the **same** idempotency key | Key created when the dialog opens, kept until success |
| `409 stale-version` or someone else claimed first | "Someone else changed this. Here is the latest." The row and dialog reload; their typed reason is kept | Refetch the item; never resend automatically |
| `409 assignee-cannot-act`, `change-problem-responsible` | The API's reason in plain words (from `api-messages.ts`) | One mapping table, unit tested for every code the API can send |
| `403` / `404` | "You can't see this item any more" and the row disappears on refresh | Never show the raw status |
| `503` scanner or API down | "Saving is paused, try again in a minute"; the list keeps showing with its "Updated" time | `error.tsx` for reads, banner for writes |
| Offline | Banner; action buttons disabled with a reason; list stays readable | `navigator.onLine` plus failed fetch |
| Stale list | "This list may be out of date" after 2 minutes without a refresh | Timestamp from the response |
| Signed out | Back to sign-in with `returnTo` the same URL | Existing pattern |

Every error shown with a correlation ID from the API's problem details, so support can find it.

## 10. Performance and automated browser testing

**Budgets (checked in CI on synthetic data):** first list render under 1.5 s on the CI machine for 50 rows;
action-required API answer under 500 ms for an organization with 2,000 open items (a new scale fixture, FND-20);
no client JavaScript bundle on `/work` above 90 KB gzipped (only the client components above); at most 4 API calls
per `/work` render (`/me`, action-required, people, and the Load 360 reads only when a panel is open); every API read
the screen uses keeps a fixed query count per request (as `QueryCounter` checks for the assign dialog, #172).

**Tests (named with requirement IDs and added to `traceability.csv`):**

- Unit (`node --test`): URL ↔ filter parsing and the allow-list; `api-messages.ts` covers every API error code;
  money and time formatting (never sums currencies, always shows the zone).
- End-to-end (Playwright, real API and PostgreSQL in CI, synthetic seed):
  - per role (dispatcher, accounting, manager, owner): the right tabs, rows and buttons; billing items hidden from
    roles without billing access; amounts never shown without `billing.read`;
  - claim, give back, assign and reassign, including a refused assignee and two browsers claiming at once;
  - upload (accepted, HEIC refused, too large), charge approve/reject (no self-approval), hold release (not by the
    setter);
  - error recovery: a forced network failure retried with the same key creates one record; a stale version shows the
    reload message and keeps typed text;
  - keyboard-only path through every UX-01 task; axe with no serious or critical violations on list, panel and every
    dialog; no horizontal scroll at 1280, 820 and 390 px;
  - another organization's item returns the "can't see" state (tenant isolation through the web layer).
- The UX-01 tasks become end-to-end scenarios, so the production screen is checked against the same tasks real
  users did.

## 11. Order of work (after UX-01 passes and the founder approves)

1. API gap G-8 (G-5, G-6, G-7 are built).
2. Shared components and `api-messages.ts` (no screen yet).
3. `/work` list: tabs, rows, filters, paging, states; read only.
4. Ownership actions (claim, give back, assign) with error recovery.
5. Load 360 panel, read only; then documents and charge and problem actions.
6. Keyboard, saved filters, responsive checks, performance budget.
7. Founder review on the Mac with synthetic data; then a second UX check with the same carrier users if UX-01
   findings changed the design.

Each step is a separate pull request to `main` with CI evidence; no agent merges its own work.
