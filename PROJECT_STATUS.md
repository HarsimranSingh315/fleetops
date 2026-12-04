# Project status

_Update this file at the end of every session that changes something. Keep it short; link to issues._

**Last updated:** 2026-12-03 by Claude (cloud workspace)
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

- B1 repository foundation merged (#1). FND-23 (#27): labels and issues #5–#28 (issue number = FND number + 4).
- FND-03 (#7) API skeleton merged (#29): Spring Boot 4.2.0, Java 21, health check, Testcontainers test.

## In progress (waiting for founder review, merge in this order)

1. #32 — FND-04 (#8) web shell: Next.js 16.5 status page, server-only API layer, 8 Playwright tests
   passing in CI with the real API and PostgreSQL.
2. #33 — FND-05 (#9) + FND-24 (#28) local environment: compose file, Makefile, `make doctor`,
   safe `make db-reset`, `.env.example`; CI runs the same `make` commands on a clean machine.
3. Dependabot #2, #3, #30, #31 (newer CI action versions): merge after the two above; Dependabot
   rebases them itself.

## Next 3 tasks

1. Founder: run it on the Mac (README "Run it on your Mac") and report anything that doesn't work.
2. FND-06 (#10): dependency and static-analysis scans for Java and npm code.
3. FND-07 (#11) + FND-08 (#12): database roles, organizations, forced row-level security (B3 starts).

## Handover / known issues

- The repo is on the free plan: `main` is not technically protected. Follow AGENTS.md §4.
- The cloud workspace cannot reach Maven Central; Java builds are verified in GitHub Actions.
- The founder's Mac has Java 27 from Homebrew; the project needs Java 21 (`temurin@21`) alongside it.
- CI shows a GitHub warning that some actions still target Node 20; Dependabot PRs #2, #3, #30, #31 address it.
- Web: ESLint stays on 9 and TypeScript on 5 until Next.js's lint plugins support newer versions (ADR-0002).
