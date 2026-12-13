# Action Required — production screen specification (for UX-01)

- **Status:** specification only. **Not built.** Production UI waits for UX-01: at least 2 real users from the
  design partner finish 4 of 5 key tasks without help, on synthetic data.
- **Data:** `GET /api/v1/work/action-required` (G-1, #155) with the corrections in #160 (blocked revenue, age,
  currency) and work ownership in #161 (#153). Field names below are the API's own. Fields marked † arrive with
  #160/#161 and are not on main until those merge.
- **Plan:** screen 1 of `docs/engineering/production-workspace-plan.md`.
- **Rules:** WCAG 2.2 AA (UX-03); every state designed (UX-04); errors say what happened and what to do (UX-05); time
  zone and currency always shown (UX-06); desktop first at 1280 px, usable at 1024 and at 390 px (UX-09).

## 1. What the person must be able to do (UX-01 tasks)

1. Open **My work** and start the most urgent item in one click.
2. Claim an unassigned item they can act on, and give one back.
3. Find every load waiting for a document and upload one without leaving the list.
4. See how much money is really blocked (revenue at risk), in CAD and USD separately.
5. Find a billing hold, see who set it and who can release it, and what happens next.

## 2. Tabs (views)

The tabs come from `view` and their counts from `page.views`†. They are always shown in this order:

| Tab | API | Shows |
| --- | --- | --- |
| My work | `view=mine` | Items where `responsibleMembershipId` is me |
| Team queue | `view=team` | Items my roles can resolve, whoever holds them |
| Unassigned | `view=unassigned` | Items with no responsible person (`responsibleBasis = roles`) |
| Waiting on others | `view=waiting` | Items someone else is responsible for |
| Billing holds | `code=BILLING_HOLD` | Holds, including problems already resolved but not yet released |
| All | none | Everything I can see |

The default tab is **My work** when it has items, otherwise **Team queue**. Revenue at risk (section 4) is a strip,
not a tab.

## 3. Layout

```
┌──────────────────────────────────────────────────────────────────────────────────────┐
│ Action required                                          Updated 14:05 MST [Refresh]  │
│ Revenue at risk:  CAD 12,400.00 approved · 2,600.00 pending   USD 3,100.00 pending    │ ← page.blocked (billing users)
├──────────────────────────────────────────────────────────────────────────────────────┤
│ [My work 4] [Team queue 11] [Unassigned 3] [Waiting on others 6] [Billing holds 2] [All]│ ← page.views
│ Kind ▾  Priority ▾  Currency ▾  Sort: Priority ▾   [Only what I can do]                  │
├──────────────────────────────────────────────────────────────────────────────────────┤
│ ● Critical  Billing hold · L-2041              held 3 h · You (assigned)   [Release hold]│
│   A problem holds billing … Customer disputes the lumper fee.                         │
│   Resolved — waiting for financial release                         [Open] [Give back] │
├──────────────────────────────────────────────────────────────────────────────────────┤
│ ▲ High      Missing POD · L-2037          delivered 2 d ago · Priya (load owner)       │
│   The load is delivered but no proof of delivery is stored.        [Upload POD] [Open] │
├──────────────────────────────────────────────────────────────────────────────────────┤
│ ■ Normal    Charges pending · L-2030   CAD 2,600.00 · pending 4 h · Accounting (roles) │
│   Charges are waiting for approval.             [Approve] [Reject] [Claim] [Open]      │
└──────────────────────────────────────────────────────────────────────────────────────┘
                                         ‹ 1 2 3 ›   50 per page
```

### Row contents

- **Heading:** priority (icon **and** word, never colour alone), the code in plain words, `loadReference`.
- **Age:**
  - When `ageBasis = blocker`†, the age shows the source: "held 3 h" (`hold_set`), "pending 4 h"
    (`charge_proposed`), "open 1 d" (`problem_opened`), "since charge saved 2 h" (`charge_saved`), "since charge or
    terms changed" (`charge_or_terms_saved`).
  - When `ageBasis = delivery`†, it shows "delivered 2 d ago": the screen never pretends to know when the blocker
    began.
  - The exact time and time zone show on hover and focus.
- **Who:** the name for `responsibleMembershipId`† from the member list, with the basis in brackets: (assigned),
  (problem owner), (load owner), or the role names when `responsibleBasis = roles`. When `namedPersonInactive`† is
  true, a quiet note: "Previous owner is no longer active".
- **Money:** `amounts` only when present. Never add rows together: a load can have several rows.
- **Second line:** `explanation`; for problems, `references.problemStatus` when not open.

### Buttons (working contextual actions)

Buttons come only from `permittedActions`, in that order, plus the ownership buttons below, plus **Open** (Load 360
panel). A button the API would refuse is never shown.

| Action | Label | What happens |
| --- | --- | --- |
| `upload_pod` | Upload POD | File picker in the side panel → `POST /loads/{id}/documents`, `documentType=pod` |
| `upload_document` | Upload document | Same, with `references.documentType` filled in |
| `upload_receipt` | Upload receipt | `POST /loads/{id}/receipts` with `references.documentType` |
| `approve_charge`, `reject_charge` | Approve, Reject | Per charge in `references.chargeIds`; reject asks for a reason |
| `propose_charge`, `update_charge`, `withdraw_charge`, `void_charge` | Add charge, Edit, Withdraw, Void | Charge form in the panel |
| `resolve_problem`, `cancel_problem` | Resolve, Cancel problem | Asks for the resolution or the reason |
| `release_hold` | Release hold | Asks for a reason; names the load in the button |
| `set_order_customer`, `update_customer`, `review_order_terms`, `amend_order_terms` | Choose customer, Edit customer, Review terms, Amend terms | Opens the customer or terms form |

Ownership buttons† (#161), shown by the API's rules:

- **Claim:** when the item is unassigned (`responsibleBasis` is roles or load_owner) and `permittedActions` isn't
  empty → `POST /work/items/{id}/claim`.
- **Give back:** when the item is assigned to me → `POST /work/items/{id}/release`.
- **Assign…:** for owner, admin and manager → a person picker listing active members whose role can resolve the
  item. A refusal (`assignee-cannot-act`) is shown in the picker.
- **Load owner:** set from the Load 360 panel → `PUT /loads/{id}/owner`.
- Each sends `assignmentVersion` (or the owner `version`) as `expectedVersion`.

## 4. Revenue at risk

- `page.blocked`†: the open charges of delivered loads that have a **real financial blocker** in the current filter
  (a readiness blocker or a billing hold), each load once per currency, approved and pending shown apart.
- An open problem with no billing impact never adds money.
- A currency filter shows only that currency.
- Hidden when `financialDetails` is false (dispatchers, managers, support).
- Label: "Revenue at risk (open charges on loads with blockers)". Never "lost revenue"; no forecasting.

## 5. Load 360 side panel

- **Open** (or Enter) opens a panel on the right at 1280 px and wider. At 1024 px it covers the list, with a Back
  button. On a phone it is a full screen.
- **Sections:**
  - stops and events with time zones;
  - documents and versions (`GET /loads/{id}/documents`);
  - charges with per-charge actions (readiness `charges`);
  - problems with history (`GET /loads/{id}/problems/{problemId}`);
  - load owner and owner history (`GET /loads/{id}/owner`†);
  - this item's assignment history (`GET /work/items/{id}/assignment`†).
- Acting in the panel reloads the panel and the list. The person's scroll, tab, filters and page are kept.

## 6. Acting safely

- Writes send an `Idempotency-Key` (kept for retries after a network error) and the expected version.
- After success, a short confirmation names the record ("Hold released on L-2041"; "You claimed Missing POD on
  L-2037").
- Risky actions (release hold, reject charge, cancel problem, unassign someone else) ask for the reason first and
  name the record in the button.

## 7. States (UX-04)

| State | When | What the person sees |
| --- | --- | --- |
| Loading | First load, tab or filter change | Header, tabs and filters stay; grey row placeholders; screen readers hear "Loading actions" |
| Empty, My work | `views.mine = 0` | "Nothing is assigned to you." with a link to Unassigned when it has items |
| Empty, other tab | `total = 0`, no filters | "Nothing needs attention here right now." and when it was checked |
| Empty, filtered | `total = 0` with filters | "No actions match these filters." and Clear filters |
| Failed | 5xx or a problem response | "We couldn't load your actions. Your work is safe. Try again." The last good list stays below, marked with its time; the correlation ID is shown small |
| Offline | No connection | Banner "You're offline. Showing the list from 14:05. Actions are paused." Buttons are disabled with that reason; nothing is queued silently |
| Permission denied | 403 | "Your role can't see this list. Ask an owner or admin if you need it." No data |
| No organization | 400 `organization-required` | "Choose a company first." with the picker |
| Stale data | List older than 2 minutes, or 409 `stale-version` | Bar "This list may be out of date. Refresh." On a 409 in a panel: "Someone else changed this at the same time. We reloaded it; check and try again." Typed text is kept |
| Already taken | 409 `already-assigned` on Claim | "Someone else just took this." The row refreshes to show who |
| Invalid filter | 400 `invalid-filter` / `invalid-page` | Filters reset with a note "Some filters weren't valid and were cleared" |

## 8. Keyboard, focus and screen readers

| Key | Does |
| --- | --- |
| `1`–`6` | Switch tabs |
| `↑` / `↓` | Move between rows |
| `Enter` | First permitted action |
| `o` | Open Load 360 |
| `c` | Claim |
| `g` | Give back |
| `Esc` | Close the panel; focus returns to the row |
| `?` | List these shortcuts |

- Shortcuts never fire while typing in a field.
- Each row is a list item with a heading; buttons have full names ("Claim Missing POD on L-2037").
- Status is text plus colour; contrast is AA.
- Amounts are read with their currency ("2,600 Canadian dollars").

## 9. Mobile (390 px) and tablet (820 px)

- **Tabs:** a horizontal scroller with counts. Filters sit behind a "Filters" button showing how many are on.
- **Rows:** stacked. Heading and age first, then who, then the explanation. Buttons wrap. The first permitted action
  is a full-width button; the rest are in a "More" menu.
- **Revenue at risk:** collapses to one line per currency.
- **No horizontal scrolling.** Touch targets are at least 44 px.
- **Uploads on a phone** use the camera or files picker. HEIC stays refused (#123), with a plain message to choose
  JPEG, PNG or PDF.

## 10. What UX-01 must answer before build

1. Is "My work, else Team queue" the right default tab for dispatchers and for accounting?
2. Are the default priorities right (critical: holds and critical problems; high: missing documents and charge
   problems; normal: the rest)?
3. Do people act from the list, or always open Load 360 first?
4. Is "assigned → load owner → roles" understandable, and is claiming used or do managers assign everything?
5. Is "delivered 2 d ago" clear enough when the real start of a blocker isn't known?
6. Does "Revenue at risk" match how the carrier talks about blocked money?

## 11. Not in this screen (yet)

Due dates and escalation reminders (founder: after carrier testing), invoice ageing (needs A5 and A-14), Resolved
today (needs a completed-work feed; proposed as a later API), real carrier data (COM-01 to COM-04 and a private CI
arrangement).
