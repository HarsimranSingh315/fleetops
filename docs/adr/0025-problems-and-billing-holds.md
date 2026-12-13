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

## Open questions (for the founder and the design partner)

- Are these problem types and priorities the right list?
- Who may release a billing hold: owner and manager only, or accounting too? Should the person who opened a hold
  be allowed to release it?
- Should a critical problem default to a hold in the interface (the API will still require an explicit choice)?

## Consequences

Disputes about amounts (short pays, credit notes, FIN-14) and settlement disputes (SET-06) stay out of scope; they
will link to a problem when they are built.
