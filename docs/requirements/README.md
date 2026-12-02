# Requirements

| File | What it is | Can it change? |
| --- | --- | --- |
| `srs-v2.4.md` | Software Requirements Specification v2.4, frozen baseline (2 Dec 2026) | **No.** Changes go into the change-request register |
| `planning-pack-g0-v0.1.md` | Change-request register (CR-12 onward), idempotency contract, state machines, financial rules, support fallback, G0 discovery guide, ADR register, v0.1 issues, founder decisions | Yes: add new CRs with the next number; never rewrite accepted ones |
| `traceability.csv` | Requirement → release → epic → issue → tests → evidence → status | Yes: updated with every pull request that touches a requirement |

## Requirement ID prefixes

PLT platform · SEC security · DOC documents · DSP dispatch · XB cross-border · SUP support ·
FIN finance · SET settlements · PRV privacy · REL reliability · UX user experience · MIG migration ·
COM commercial · A assumptions · D decisions · CR change requests.

## Traceability rules (checked by `scripts/check_traceability.py` in CI)

- Every row's `requirement_id` must appear in the SRS or the planning pack.
- `status` is one of `planned`, `in_progress`, `verified`, `deferred`.
- Rows in the current release must name an `issue`.
- `in_progress` rows need an `issue`; `verified` rows also need `test_ids` and an `evidence` link.
- `test_ids` are separated by `;` and must start with the requirement ID without its dash
  (e.g. `SEC02_queryWithoutTenantReturnsNoRows`).
