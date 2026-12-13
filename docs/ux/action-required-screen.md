# Action Required — production screen specification (for UX-01)

- **Status:** specification only. **Not built.** Production UI waits for UX-01: at least 2 real users from the
  design partner finish 4 of 5 key tasks without help, on synthetic data.
- **Data:** `GET /api/v1/work/action-required` (G-1, #155/#156). Field names below are the API's own.
- **Plan:** screen 1 of `docs/engineering/production-workspace-plan.md`.
- **Rules:** WCAG 2.2 AA (UX-03); every state designed (UX-04); errors say what happened and what to do (UX-05); time
  zone and currency always shown (UX-06); desktop first at 1280 px, usable at 1024 and at 390 px (UX-09).

## 1. What the person must be able to do (UX-01 tasks)

1. Find the most urgent thing to do and start it in one click.
2. See only what they can act on (`actionable=true`), then everything.
3. Find every load waiting for a document and upload one.
4. See how much money is blocked, in CAD and USD separately.
5. Find who is responsible for a billing hold and what happens next.

## 2. Layout

```
┌───────────────────────────────────────────────────────────────────────────────┐
│ Action required                                   Updated 14:05 MST  [Refresh]│
│ Blocked (open charges on these loads):  CAD 12,400.00   USD 3,100.00          │  ← page.blocked (billing users only)
├───────────────────────────────────────────────────────────────────────────────┤
│ [Only what I can do ✓]  Kind: All ▾  Priority: All ▾  Currency: All ▾  Sort ▾ │  ← actionable, kind, priority, currency, sort
│ Billing hold 2 · Missing POD 7 · Required document 3 · Charges pending 4 …    │  ← page.counts (chips filter by code)
├───────────────────────────────────────────────────────────────────────────────┤
│ ● Critical  Billing hold · L-2041                         3 h · Assigned: Priya│
│   A problem holds billing … Customer disputes the lumper fee.                  │
│   Status: resolved — waiting for financial release                              │
│   [Release hold]  [Open load]                                                   │
├───────────────────────────────────────────────────────────────────────────────┤
│ ▲ High      Missing POD · L-2037                          2 d · Dispatcher     │
│   The load is delivered but no proof of delivery is stored.                     │
│   [Upload POD]  [Open load]                                                     │
├───────────────────────────────────────────────────────────────────────────────┤
│ ■ Normal    Charges pending · L-2030              CAD 2,600.00 · 1 d · Accounting│
│   Charges are waiting for approval.                                             │
│   [Approve]  [Reject]  [Open load]                                              │
└───────────────────────────────────────────────────────────────────────────────┘
                                   ‹ 1 2 3 ›   50 per page
```

- One row per `item`. Row heading: priority (icon **and** word, never colour alone), the code shown as plain words,
  `loadReference`. Right side: `amounts` (only when present), age from `ageHours` ("3 h", "2 d"), and the
  responsible person (`assignedMembershipId` → member's name) or else the roles (`responsibleRoles`).
- Second line: `explanation`. For problems, `references.problemStatus` when not open ("resolved — waiting for
  financial release").
- Buttons: **only** the actions in `permittedActions`, in that order, plus "Open load". Labels: `upload_pod` →
  Upload POD, `upload_document` / `upload_receipt` → Upload document / Upload receipt (pre-filled with
  `references.documentType`), `approve_charge` → Approve, `reject_charge` → Reject, `resolve_problem` → Resolve,
  `cancel_problem` → Cancel problem, `release_hold` → Release hold, `propose_charge` → Add charge,
  `update_charge` → Edit charge, `withdraw_charge` → Withdraw, `void_charge` → Void, `set_order_customer` → Choose
  customer, `update_customer` → Edit customer, `review_order_terms` → Review terms, `amend_order_terms` → Amend
  terms.
  An action not in the list is never shown, so the screen never offers something the API will refuse.
- The blocked strip shows each currency separately (`page.blocked`); never a combined total. Hidden when
  `financialDetails` is false.
- The page never adds up `amounts` across rows (a load can have several rows; `blocked` already counts each load
  once).

## 3. Acting from the list

- Each action opens a small panel on the right (not a new page); the list stays in place.
- Writes send an `Idempotency-Key` and the expected version (charge `version` from Load 360 or readiness; problem
  `version` from the problem detail). A retry after a network error reuses the same key.
- After success: a short confirmation naming the record ("Hold released on L-2041"), then the list reloads. The
  acted-on row disappears or changes; the person's place in the list (scroll, filters, page) is kept.
- Risky actions (release hold, reject charge, cancel problem) ask for the reason first, in the panel, and name the
  record in the button ("Release hold on L-2041").

## 4. States (UX-04)

| State | When | What the person sees |
| --- | --- | --- |
| Loading | First load or a filter change | The header and filters stay; rows show as grey placeholders (no spinner over the page). Screen readers hear "Loading actions". |
| Empty (nothing to do) | `total = 0` with no filters | "Nothing needs your attention right now." and when it was checked. No illustration needed. |
| Empty (filtered) | `total = 0` with filters | "No actions match these filters." and a "Clear filters" button. |
| Failed | 5xx or a problem response | "We couldn't load your actions. Your work is safe. Try again." with "Try again"; the last good list stays visible below, marked "Last updated 14:05". The correlation ID is shown small for support. |
| Offline | The browser reports offline, or a request can't reach the server | A banner: "You're offline. Showing the list from 14:05. Actions are paused." Action buttons are disabled with that reason; nothing is queued silently. |
| Permission denied | 403 (e.g. a driver) | "Your role can't see this list. Ask an owner or admin if you need it." No data is shown. |
| No organization | 400 `organization-required` | "Choose a company first." with the organization picker. |
| Stale data | List older than 2 minutes, or a write answered `409 stale-version` | A bar: "This list may be out of date. Refresh." On a 409 inside a panel: "Someone else changed this at the same time. We reloaded it; check and try again." The person's typed reason is kept. |
| Invalid filter | 400 `invalid-filter` / `invalid-page` (e.g. an old bookmark) | Filters reset to defaults with a note "Some filters weren't valid and were cleared." |

## 5. Keyboard and accessibility

- Tab order: Refresh → filters → code chips → rows. Arrow keys move between rows; Enter opens the first permitted
  action; "o" opens the load. Visible focus everywhere.
- Each row is a list item with a heading (priority, code, load); buttons have full names ("Upload POD for
  L-2037").
- Priority and status are text plus colour. Contrast AA. Amounts are read as "2,600 Canadian dollars".
- Times show the organization's time zone ("14:05 MST"); ages are relative with the full time on hover and focus.

## 6. What UX-01 must answer before build

1. Is one list for everyone right, or do dispatchers and accountants want separate default filters?
2. Are the default priorities right (critical: holds and critical problems; high: missing documents and charge
   problems; normal: the rest)?
3. Do people want to act from the list, or always open Load 360 first?
4. Is "assigned person, else roles" understandable before named load owners exist (#153)?
5. Is a 2-minute stale warning right for a dispatch office?

## 7. Not in this screen (yet)

Due dates and reminders (founder: later, after carrier testing), named load owners and per-blocker assignment
(#153), invoice ageing (needs A5 and A-14), real carrier data (COM-01 to COM-04 and a private CI arrangement).
