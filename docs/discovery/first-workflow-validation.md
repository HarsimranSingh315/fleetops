# First workflow: the partner check

For the founder to ask the carrier's owner or a dispatcher before ADR-0009 is revised and approved
(WF-01, #81; CR-12). Claude doesn't contact anyone.

## The question

> Is order → load → board the first thing you want to try, and is there one field you need to evaluate it?

**What the demo shows:** a dispatcher creates a synthetic freight order with a reference, then its linked load with a pickup and a delivery stop, and sees the load on a board.

**Enough evidence for this synthetic local slice:** a short written answer, or notes from a call with a dispatcher.

## Recording the answer

- Save it in this folder as `YYYY-MM-DD-wf01-partner-check.md`.
- Keep what they said separate from your interpretation.
- **Redact:** no customer or shipper names, addresses, rates, phone numbers or emails (see `README.md`).

## What happens next

- **"Yes", with no extra field:** the slice stays as it is.
- **"Yes", with one field:** add that field to ADR-0009 and #81 before approval.
- **"No", or "something else first":** this goes back to the founder before any building continues.

## Later discovery (not needed for this slice)

These help later releases (A-01, A-04, A-05 and the board):
- Where new loads come from today, and who enters them.
- What must be known at booking.
- How many stops a normal load has.
- Whether appointments are windows or fixed times, and which time zones loads cross.
- Units, currency and equipment types.
- What the morning board must show.
