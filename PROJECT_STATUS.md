# Project status

_Update this file at the end of every session that changes something. Keep it short; link to issues._

**Last updated:** 2026-12-02 by Claude (cloud workspace)
**Current phase:** bootstrap B2 — running skeleton
**Next release:** v0.1 (platform foundation)

## Gates

| Gate | State | Notes |
| --- | --- | --- |
| Engineering plan approved (E-01) | Done | 2 Dec 2026; free GitHub plan, personal account, cloud + Mac agents |
| Platform work (B1–B5) may start | Yes | Uses no customer data |
| A-01 Current carrier software known | **Open** | Ask the carrier owner |
| A-02 Top carrier problems known | **Open** | Discovery sessions (planning pack, G0 guide) |
| Design-partner agreement signed (COM-01–04) | **Open** | Blocks any real carrier data |
| Identity vendor chosen (F-03) | Open | Needed by B4 (#16 is labelled `blocked`) |
| Hosting provider chosen (F-04) | Open | Needed by B5 (#25 is labelled `blocked`); no spend without approval |

## Done

- B1 repository foundation merged (#1).
- FND-23 (#27): labels and issues #5–#28 for FND-01…FND-24 (issue number = FND number + 4).
  FND-01 (#5), FND-02 (#6) and FND-23 (#27) closed.
- FND-03 (#7) API skeleton: pull request #29, CI green (2 tests, real PostgreSQL 17):
  https://github.com/HarsimranSingh315/fleetops/actions/runs/46848639481

## In progress

- #29 waiting for founder review.
- Dependabot pull requests #2, #3, #4 (newer versions of checkout, setup-python, gitleaks-action):
  founder reviews each; merge only if its CI is green.

## Next 3 tasks

1. Founder: merge #29.
2. FND-04 (#8): Next.js shell with a server-side API layer and a page showing "API up, database up".
3. FND-05 (#9) + FND-24 (#28): `infrastructure/local/compose.yaml`, `Makefile`, `make doctor`, `.env.example`.

## Handover / known issues

- The repo is on the free plan: `main` is not technically protected. Follow AGENTS.md §4.
- The cloud workspace cannot reach Maven Central; Java builds are verified in GitHub Actions.
- Running the API on a Mac today needs a PostgreSQL started by hand; FND-05 makes it one command.
- The founder's Mac has Java 27 from Homebrew; the project needs Java 21 (`temurin@21`) alongside it.
- CI shows a GitHub warning that some actions still target Node 20; Dependabot PRs #2–#4 address it.
