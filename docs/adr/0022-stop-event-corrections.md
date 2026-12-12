# ADR-0022: Correcting a stop-event time without losing the original

- **Status:** **Proposed**, for founder review. Written 12 Dec 2026 from the founder's decisions on #101.
  **Carrier validation pending.** Change request: CR-31 (proposed).
- **Requirements:** DSP-10, SEC-07, SEC-08, CR-14, CR-15, FIN-02, FIN-05.

## Context

A dispatcher who types a wrong arrival or departure time can't fix it today: stop events are append-only for
the API by design (V202612101000). Wrong times will later feed detention charges (DSP-12) and billing
readiness (FIN-02), so a fix must be possible, controlled and fully traceable.

## Decision (proposed)

### 1. The original stays; a correction is appended

- **New table `stop_event_correction`:** event, previous time, corrected time, reason code, optional note,
  corrected by (membership), corrected at, idempotency key.
  - Insert-only for the API, like `stop_event`; the database refuses update and delete.
  - Forced row-level security, composite tenant keys, and the usual write guard for suspended organizations.
- **The event's effective time** is the corrected time of its latest correction, else its original time.
  The board, readiness and (later) detention use the effective time.
- **The board shows** "corrected" next to a corrected time. The load's history lists every correction:
  who, when, previous value, new value, reason.

### 2. Who and why

- **New permission `loads.correct`** for owner, admin, manager and dispatcher (founder, 12 Dec 2026).
  Support, accounting and driver can't correct.
- **A reason is required:**
  - fixed codes: *typing mistake*, *wrong stop*, *time reported late by driver*, *clock or time-zone mistake*,
    *other*;
  - *other* needs a short note;
  - the note stays out of the audit log (only codes and IDs go there, as for every audit event).

### 3. Rules, enforced in the database

- **The corrected time keeps the order of the load's events:**
  - each event stays after the one before it and before the one after it, using effective times;
  - the time is not more than 10 minutes in the future.
- **Commands are idempotent (CR-14):** a retry with the same key replays; the same key with a different
  body is refused.
- **Concurrency:** the load row is locked for the correction, so two corrections at once happen one after the
  other, and the second is checked against the first.
- **Audit:** every correction is audited as `stop_event.corrected` (IDs and the reason code only).
- **Status:** correcting a time never changes the load's status (CR-15). Statuses come from which events
  exist, not from their times.

### 4. After money is involved

- **Before an invoice is issued:** an authorized correction is allowed. Billing readiness, and detention once
  it exists (WF-04 B), are recalculated from effective times when next read. Nothing is stored that would go
  stale.
- **After an invoice is issued for the load (WF-04 C):** a correction by dispatch is **refused** with a
  clear message. A controlled accounting workflow takes over. Its design comes with invoicing; under FIN-05
  it likely means a credit note and a corrected invoice, with the correction as evidence.

### 5. API and screens (when built)

- `POST /api/v1/loads/{id}/stops/{stopId}/events/{eventType}/corrections`, with `{ occurredAt, reason, note? }`
  and an idempotency key. It answers with the load as the board shows it. Errors are RFC 9457 with fixed
  codes: `time-before-previous`, `time-after-next`, `time-in-future`, `reason-required`, `invoiced`.
- On the board, a "Correct time" action next to a recorded time opens a small panel. It shows the original
  time, a time field filled in with the current value, the reason and the note.

## Tests (when built)

- Each order rule, for each position of the event (first, middle, last).
- A correction of a correction.
- Concurrent corrections on one load.
- Retry and key reuse.
- Every role.
- Cross-tenant: 404.
- Insert-only for the API role.
- The audit row contains no free text.
- Effective times are used by the board and by readiness.
- e2e: correct a time with a reason and see "corrected" and the history.

## Consequences

- Good: mistakes can be fixed without losing evidence. Detention and billing will rest on times anyone can
  audit.
- Cost: one table and one permission. Every reader of event times must use effective times; a database
  view keeps that in one place.
