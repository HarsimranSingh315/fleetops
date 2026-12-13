# ADR-0025: Problems, disputes and billing holds

- **Status:** Proposed, 12 Dec 2026 (synthetic development; carrier validation and founder decisions pending)
- **Issue:** #142 (WF-04 A4), tracker #94
- **Requirements:** DSP-11, FIN-02, K-16

## Context

FIN-02 says a load is not ready to bill while a critical problem is open, and that a manager can override with a
reason. Until A4, readiness reported `PROBLEMS_NOT_TRACKED` (unknown) because FleetOps held no problems.

## Decision

1. **One record for problems and disputes** on a load (`load_problem`, dispatch module): type (delay, breakdown,
   refused or damaged freight, shortage, detention, border hold, customer dispute, rate dispute, missing document,
   other), priority (critical, high, normal), responsible person (an active member), summary, optional evidence (a
   stored document of the same load), status, resolution, timestamps.
2. **Billing impact is explicit**, chosen when the problem is opened: `hold` or `none`. Priority alone never decides
   whether billing stops, so nothing is inferred.
3. **State machine** in the database (CR-15): `open` → `open` (edits), `resolved` (with a resolution) or `cancelled`
   (with a reason). Closed problems never change. Every version is a snapshot in `load_problem_event`, and each change
   is audited (`problem.changed`, code = status, `hold_released` or `hold_set`).
4. **Override (FIN-02):** `release-hold` sets the impact to `none` with a reason while the problem stays open. It
   needs `billing.hold_release` (owner, manager). An edit can add a hold but can't remove one. A reason belongs to
   the change that needed it and is never carried into a later version.
5. **Readiness:** an open problem with a hold is a `BILLING_HOLD` blocker that names the problem, its type,
   priority and responsible person; other open problems are `PROBLEMS_OPEN` (information); otherwise
   `NO_BILLING_HOLDS` (met). Billing reads problems only through `ProblemService.openProblems`.
6. **Permissions:** `problems.manage` for every office role (owner, admin, manager, dispatcher, support,
   accounting); reading uses `loads.view`. Drivers report problems later through the driver app (v0.3).

## A4.1 — operational resolution and financial release are separate (#145; founder, 12 Dec 2026)

Decided on #142 after the Codex review, which found that closing a held problem removed the hold:

1. Resolving or cancelling a problem never changes its billing impact. A closed problem that holds billing still
   blocks readiness (`BILLING_HOLD`, with the problem's status) until a financial release.
2. Only an owner or a manager releases a hold (`billing.hold_release`), with a reason, on an open or a closed
   problem. Accounting cannot release by default.
3. The person who set the hold (`hold_set_by`, written only by the database trigger) cannot release it
   (`409 independent-release-required`). A sole-manager exception is not built; it may come later only if a
   carrier needs it.
4. No release through editing, reassignment, resolution or cancellation. A closed problem accepts only a release.
5. The database enforces the same rules (reason, independent releaser, releaser's role from
   `billing_hold_release_roles()`, which a test keeps equal to the role matrix), so a bug in the API can't bypass
   them. Every version stays in the history; the audit code is `hold_released` or `hold_set`.
6. **Existing holds (#150):** the migration sets `hold_set_by` from the problem's history
   (`hold_setter_from_history`: whoever saved the latest change from no hold to hold), not from the opener, because
   another person may have added or re-applied the hold. If any hold's history is incomplete, the migration stops
   for a manual review instead of guessing.
7. Readiness returns each held problem's permitted actions for the caller (resolve and cancel while open; release
   only for someone allowed who didn't set the hold).

## Migration exception record (#150; founder, 12 Dec 2026)

`V202612122000__billing_hold_controls.sql` was corrected in place in #151, before it reached main. This is a
**one-time pre-main exception**, accepted by the founder on the condition that no persistent database had applied the
old version. The founder confirmed that only CI and test databases had (no local Mac database, demo or staging).
The rule stays: a migration that has reached main or any persistent database is never edited; a correction goes in
a new migration.

## Open questions (for the founder and the design partner)

- Are these problem types and priorities the right list? (Configurable defaults, pending carrier validation.)
- Should a critical problem default to a hold in the interface (the API will still require an explicit choice)?
- A sole-manager release exception, if a small carrier has only one manager or owner.

## Consequences

Disputes about amounts (short pays, credit notes, FIN-14) and settlement disputes (SET-06) stay out of scope; they
will link to a problem when they are built.
