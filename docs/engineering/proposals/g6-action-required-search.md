# Proposal G-6: search on the action-required list

- **Status:** **Proposal** for founder approval (13 Dec 2026). Not started. One small PR to `main` when approved.
- **Issue:** #155, #104; plan: [frontend-workspace-implementation.md](../frontend-workspace-implementation.md) §4.
- **Requirements:** FIN-02, SEC-06 (existing rows in `traceability.csv`).

## Problem

UX-01 task A4 ("a customer calls: their grain load is late") needs search by customer or load. The prototype filters
in the browser, which only works for the rows on the current page. `GET /api/v1/work/action-required` has no text
parameter.

## API

New optional parameter `q` on `GET /api/v1/work/action-required`:

- Matches, case-insensitive and ignoring accents, anywhere in: the **load reference**, the **customer name**, and the
  **blocker name** shown on the screen (for example "missing POD").
- 2 to 100 characters after trimming; otherwise 400 `invalid-query` (problem details).
- Applied with the other filters **before** paging, sorting and the tab counts (`views`), so counts and pages match
  the search. Revenue at risk (`blocked`) follows the filtered list, as for every other filter.
- Never matches hidden content: only fields the caller already sees on that item. It does not search free text
  (problem summaries, reasons), amounts or charge details, so search can't be used to probe hidden money.

## Server-side rules

- The list is already built in memory per request (`ActionRequired.page`); `q` becomes one more condition in
  `matches(...)`. No SQL `LIKE` and no index needed at current sizes; revisit with the FND-20 scale fixture (2,000 open
  items target in the frontend plan).
- The query text is not logged (it may contain a customer name).

## Tests (to be added to `traceability.csv`)

- `FIN02_searchFindsByLoadReferenceCustomerAndBlockerName`
- `FIN02_searchAppliesBeforePagingAndCounts`
- `SEC06_searchNeverMatchesHiddenItemsOrFields` (a dispatcher searching for a billing blocker name gets nothing; no
  match on amounts or reasons)
- `SEC06_searchStaysInsideTheCallersOrganization`
- 400 for 1 character and for 101 characters.

## Size and order

Half a day: parameter, filter, tests. No migration. Build after UX-01, with the production list (frontend plan
step 1).
