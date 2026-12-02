# Project status

_Update this file at the end of every session that changes something. Keep it short; link to issues._

**Last updated:** 2026-12-02 by Claude (cloud workspace)
**Current phase:** bootstrap B1 — repository foundation (pull request open, waiting for founder review)
**Next release:** v0.1 (platform foundation)

## Gates

| Gate | State | Notes |
| --- | --- | --- |
| Engineering plan approved (E-01) | Done | 2 Dec 2026; free GitHub plan, personal account, cloud + Mac agents |
| Platform work (B1–B5) may start | Yes | Uses no customer data |
| A-01 Current carrier software known | **Open** | Ask the carrier owner |
| A-02 Top carrier problems known | **Open** | Discovery sessions (planning pack, G0 guide) |
| Design-partner agreement signed (COM-01–04) | **Open** | Blocks any real carrier data |
| Identity vendor chosen (F-03) | Open | Needed by B4 |
| Hosting provider chosen (F-04) | Open | Needed by B5; no spend without approval |

## Done

- Private repository created (`HarsimranSingh315/fleetops`).
- B1 (this pull request): rule files, SRS v2.4 and plans imported into `docs/`, traceability matrix
  and its CI check, secret scanning, issue and pull request templates, Dependabot for GitHub Actions.

## In progress

- B1 pull request review by the founder.

## Next 3 tasks

1. Founder: review and merge the B1 pull request.
2. FND-23: create labels and the FND-01…FND-24 issues on GitHub from the planning pack.
3. B2: FND-03 (Spring Boot skeleton), FND-04 (Next.js shell), FND-05 + FND-24 (compose, Makefile).

## Handover / known issues

- The repo is on the free plan: `main` is not technically protected. Follow AGENTS.md §4.
- The cloud workspace cannot reach Maven Central; Java builds will be verified in GitHub Actions.
- The founder's Mac has Java 27 from Homebrew; the project needs Java 21 (`temurin@21`) alongside it.
