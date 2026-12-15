# FleetOps visual reference: the Dispatch Desk

**Status:** adopted as the visual reference for every FleetOps module (founder, 15 Dec 2026). This is a design
reference, not approval to build production screens: those still wait for UX-01 (#104) and founder authorization.

**Source of truth:** [`prototypes/dispatch-desk-preview/reference.html`](prototypes/dispatch-desk-preview/reference.html)
(SHA-256 `18afbd00…a16a8c`, never edited). The CSP-safe build in the same folder is the working copy. If this page and
the reference disagree, the reference wins until this page is corrected.

## Principles

1. **Work first.** The main screen is a dense list of loads; details open beside it (or over it on small screens).
   No dashboard card grids, hero numbers, gradients or decorative illustrations.
2. **One accent.** Navy for the frame, one green for the primary action and the current place. Colour never carries
   meaning alone: every status is a word, every warning has text.
3. **Plain trucking words.** Load, pickup, delivery, POD, appointment, ETA, arrived, departed, claim, hold.
4. **Every time is named.** Appointment, estimated arrival, actual arrival and actual departure are different facts
   and are always labelled; times show the facility's zone (`MT`). An estimate is never shown as an actual time.
5. **Money keeps its currency.** `USD 1,950.00`, tabular figures, never a total across currencies.
6. **Keyboard and screen reader are first-class.** Visible focus, `/` for search, ↑/↓ in lists, Esc closes, focus
   returns to where the user was.

## Tokens (from the reference CSS)

| Role | Value | Notes |
| --- | --- | --- |
| Frame (header) | `#10273a` | Nav text `#c6d5de` (10.2:1), hover/current background `#203c50` |
| Current-place indicator | `#68e1bf`, 3 px bar under the nav item | 9.6:1 on navy |
| Primary action / current tab | `#006d58` (hover `#005443`) | White text on it 6.3:1 |
| Text | `#172c40` | 14.3:1 on white, 13.1:1 on the page |
| Secondary text | `#596b7b` | 5.5:1 on white, 5.0:1 on selected row |
| Page / surface | `#f3f5f7` / `#ffffff` | Sheets: 1 px `#d6dfe5`, radius 9 px, shadow `0 1px 2px #122b4010` |
| Rules | `#dae1e6`, rows `#e2e8ec` | Decorative only |
| Load ID | `#16507b`, weight 650 | 8.5:1 |
| Selected row | `#eaf6f2` + 4 px inset green on the first cell | |
| Focus ring | 3 px `#4595d2` | 3.2:1 (meets 3:1) |
| Status tags (text / background) | blue `#245d93/#e9f2fd`, amber `#855000/#fff2d5`, green `#00644f/#def4eb`, grey `#516274/#eef1f4`, red `#ae3823/#ffebe6` | All ≥ 5.4:1; radius 4 px, 0.8 rem, weight 600 |
| Notice (problem / OK) | `#fff2eb` + 3 px `#da6a41` left bar, text `#763622`; `#ecf7f4` + `#17977c`, text `#125d50` | |
| Type | System stack `-apple-system, BlinkMacSystemFont, "Segoe UI", Arial, sans-serif`, 16 px / 1.45 | h1 1.71 rem, h2 1.2 rem, table 0.89 rem, small 0.83 rem |
| Rows | 66 px comfortable, 52 px compact | Table headers sticky, `#f4f6f8` |
| Controls | Buttons radius 6 px, 0.89 rem, weight 550; min height 38 px in toolbars | |
| Layout | List `minmax(0,1fr)` + panel `clamp(350px,28vw,450px)`, gap 16 px, max width 1880 px | |
| Breakpoints | 1200 (tighter), **1050** (panel becomes slide-over), **760** (rows stack, nav scrolls) | |

Contrast figures were calculated with the WCAG 2.x formula on 15 Dec 2026.

**One fix needed before production:** input and button borders (`#cdd7de`, `#cbd5dc`) are about 1.5:1 against
white. WCAG 2.2 (1.4.11) asks for 3:1 where the border is what shows a control is there (the search box, form fields).
`#7d8d9a` reaches 3.4:1 on white and 3.1:1 on the page. Change it in the production tokens, not in the reference.

## Mapping to the web app's tokens

The production app keeps its Tailwind `@theme` names (ADR-0029, `apps/web/src/app/globals.css`); the values move to
the Dispatch Desk set when production screens start. Proposed mapping (not applied yet):

| Existing token | Today | Dispatch Desk value |
| --- | --- | --- |
| `--color-ink` | `#13212e` | `#172c40` |
| `--color-muted` | `#536273` | `#596b7b` |
| `--color-paper` | `#f5f7f9` | `#f3f5f7` |
| `--color-rule` | `#d8dee5` | `#dae1e6` |
| `--color-brand` | `#1b3a5c` | `#10273a` (frame) |
| `--color-good` | `#1f6f43` | `#006d58` |
| `--color-bad` | `#a32a1f` | `#ae3823` |
| `--color-warn` | `#8a5300` | `#855000` |
| `--color-nav-current` | `#e6edf4` | `#203c50` + `#68e1bf` bar |
| new: `--color-select`, `--color-focus`, `--color-field-border` | — | `#eaf6f2`, `#4595d2`, `#7d8d9a` |

## Patterns every module reuses

- **App shell:** navy header, logo, main navigation with the green bar, organization, user. Page title with the
  date and time zone underneath, page commands on the right.
- **Work list:** tabs with counts → search (with `/`) and filters → table → footer with the count and the zone.
- **Detail panel:** title + status tag, tabs (Stops, Documents, Activity), a notice that says what matters now, the
  next action as the one primary button, follow-up (claim), notes.
- **Dialogs:** native `<dialog>`, one question, labelled fields, the error shown in the dialog, Cancel + one primary.
- **Empty and error states:** say what happened and what to do; "Clear filters" when filters hide everything.

## What not to take from the reference into production

Inline scripts and handlers, the sample data, client-side business rules, pretend map positions and simulated
document receipt. See [dispatch-desk-component-map.md](dispatch-desk-component-map.md).
