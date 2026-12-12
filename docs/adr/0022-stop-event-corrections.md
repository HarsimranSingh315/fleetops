# ADR-0022: Correcting a stop-event time without losing the original

- **Status:** **Proposed.** Roles and reasons approved by the founder on 12 Dec 2026, after review; revised
  the same day: wrong-stop removed, future-time rule reconciled, stale forms covered. **Carrier validation
  pending; not approved for build.** Change request: CR-31 (proposed).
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
- **A reason is required.** Fixed codes (founder, 12 Dec 2026):
  - `incorrect_time`: wrong hour or minute typed;
  - `incorrect_date`: wrong day typed;
  - `time_zone_error`: entered in the wrong zone or with the wrong offset;
  - `delayed_driver_report`: the driver reported the real time later;
  - `verified_evidence`: a document or telematics record shows the real time;
  - `other`: needs a short explanation (1 to 200 characters).

  The explanation stays out of the audit log; only codes and IDs go there, as for every audit event.
- **Not a time correction: an event recorded against the wrong stop.** Changing a time can't fix that. It
  needs a separate audited workflow (section 6), so it isn't a reason here.

### 3. Rules, enforced in the database

- **The corrected time keeps the order of the load's events:** each event stays at or after the one before it
  and at or before the one after it, using effective times. Equal times are allowed, as when recording.
- **Future times, the same rule as recording:** a corrected time may be at most 10 minutes after *now*. That
  is the existing allowance for clock differences when an event is recorded (WF-03). Both rules apply
  together. A correction is refused if it is in the future beyond 10 minutes, or if it breaks the order.
  The next event's time is never pushed by a correction: if the order would break, that event must be
  corrected first, by its own correction.
- **Commands are idempotent (CR-14):** a retry with the same key replays; the same key with a different
  body is refused.
- **Concurrency:** the load row is locked for the correction, so two corrections at once happen one after the
  other, and the second is checked against the first.
- **Stale forms:** the form sends the effective time it showed (`expectedOccurredAt`). If that's no longer
  the effective time (someone corrected it in between), the correction is refused with `stale-event`:
  "This time was changed by someone else. Check the new time." Nothing is saved.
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

- `POST /api/v1/loads/{id}/stops/{stopId}/events/{eventType}/corrections`, with `{ occurredAt, reason, explanation?, expectedOccurredAt }`
  `expectedOccurredAt`, and an idempotency key. It answers with the load as the board shows it. Errors are
  RFC 9457 with fixed codes: `time-before-previous`, `time-after-next`, `time-in-future`, `reason-required`,
  `explanation-required`, `stale-event`, `invoiced`.
- On the board, a "Correct time" action next to a recorded time opens a small panel. It shows the original
  time, a time field filled in with the current value, the reason and the note.

### 6. Separate workflow, proposed: an event recorded against the wrong stop

Example: the arrival at stop 2 was recorded on stop 1. A time correction can't fix it, and moving events
between stops changes the load's progress, and maybe its status. Proposal for a later decision:
- **"Void and re-record":** an authorized person voids the wrong event, with a reason. The void is appended
  and audited; the original stays visible as voided. Then the right event is recorded on the right stop with
  its real time.
- **Voiding is allowed only from the end:** the last recorded event, then the one before it. So the load's
  status can be recalculated step by step, through the existing transition table and history.
- **After invoicing:** refused, as for corrections.

Its own change request and ADR come when the carrier confirms this happens often enough to need it.

## Tests (when built)

- Each order rule, for each position of the event (first, middle, last); equal times allowed.
- The 10-minute future allowance at its edge, together with the order rules.
- A stale form (`stale-event`); `other` without an explanation.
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
