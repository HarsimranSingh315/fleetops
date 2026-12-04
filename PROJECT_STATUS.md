# Project status

_Update this file at the end of every session that changes something. Keep it short; link to issues._

**Last updated:** 2026-12-03 by Claude (cloud workspace)
**Current phase:** bootstrap B2 done; B3 (data and tenant foundation) next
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

- B1 repository foundation (#1). FND-23 (#27): labels and issues #5–#28 (issue number = FND number + 4).
- B2 running skeleton: FND-03 API (#29), FND-04 web shell (#32), FND-05 + FND-24 local environment (#33),
  CI actions on newest versions (#40).
- **First run on the founder's Mac (2026-12-03):** `make doctor` all green, `make up`, `make api`
  (Spring Boot 4.2.0 on Java 21 connected to PostgreSQL 17), `make web` served the status page.

## In progress (waiting for founder review)

- #43 — `mvnw.cmd` showed as modified after every clone (line endings).
- This pull request — `make api` explains when the database isn't running; Next.js no longer writes
  its own AGENTS.md into apps/web or picks up stray lock files from parent folders.

## Next 3 tasks

1. FND-06 (#10): dependency and static-analysis scans for Java and npm code.
2. FND-07 (#11): database roles; Flyway runs as owner, the app as `fleetops_app`.
3. FND-08 (#12): organizations and memberships with forced row-level security.

## Handover / known issues

- The repo is on the free plan: `main` is not technically protected. Follow AGENTS.md §4.
- The cloud workspace cannot reach Maven Central; Java builds are verified in GitHub Actions.
- The founder's Mac has Java 27 from Homebrew; the project needs Java 21 (`temurin@21`) alongside it.
- CI shows a GitHub warning that some actions still target Node 20; Dependabot PRs #2, #3, #30, #31 address it.
- Web: ESLint stays on 9 and TypeScript on 5 until Next.js's lint plugins support newer versions (ADR-0002).
- Dependabot skips TypeScript >= 6.1, ESLint 10, @types/node majors and REST Assured 7 for now (#40); REST Assured upgrade tracked in #41.
- The founder's home folder has a stray `.git` (owned by another user) and `package-lock.json`; not part of this project. Never add `/Users/harsimran` as a Git safe.directory.
