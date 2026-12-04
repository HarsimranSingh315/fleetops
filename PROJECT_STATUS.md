# Project status

_Update this file at the end of every session that changes something. Keep it short; link to issues._

**Last updated:** 2026-12-03 by Claude (cloud workspace)
**Current phase:** B3 (data and tenant foundation): FND-07, FND-08, FND-09 done; identity (ADR-0005) next
**Next release:** v0.1 (platform foundation)

## Gates

| Gate | State | Notes |
| --- | --- | --- |
| Engineering plan approved (E-01) | Done | 2 Dec 2026; free GitHub plan, personal account, cloud + Mac agents |
| Platform work (B1–B5) may start | Yes | Uses no customer data |
| Business features (v0.2) | **Synthetic data only** | CR-26 approved 4 Dec 2026; real data needs written authorization |
| Provider integration (Samsara) | **Blocked** | Needs INT-01 (#51) verified access and INT-02 (#52) approved contract |
| A-01 Current carrier software known | **Partly answered** | Samsara (founder, 4 Dec 2026). Still unknown: what they use for loads, invoices and factoring |
| A-02 Top carrier problems known | **Open** | Desk research done (link in `docs/discovery/2026-12-04-founder-samsara-decision.md`); confirm top three with the dispatcher |
| Design-partner agreement signed (COM-01–04) | **Open** | Blocks any real carrier data |
| Identity vendor chosen (F-03) | Open | Needed by B4 (#16 is labelled `blocked`) |
| Hosting provider chosen (F-04) | Open | Needed by B5 (#25 is labelled `blocked`); no spend without approval |

## Done

- B1 repository foundation (#1). FND-23 (#27): labels and issues #5–#28 (issue number = FND number + 4).
- B2 running skeleton: FND-03 API (#29), FND-04 web shell (#32), FND-05 + FND-24 local environment (#33),
  CI actions on newest versions (#40), clone line-ending fix (#43), friendlier `make api` and
  Next.js fixes (#44), TypeScript 6.0.3 (#42, Dependabot), VS Code tasks and debug settings (#45).
- FND-07 (#11, #47): database roles `fleetops_owner` / `fleetops_app` / `fleetops_readonly` (ADR-0004).
  The founder recreates `.env` once after pulling (README).
- FND-07 review (#50): read-only role can't log in until reporting is designed (#55); 14 role tests.
- Founder decisions (#49): CR-24 to CR-27, ADR-017 (Proposed), AGENTS.md gates (synthetic data only;
  no provider integration code before INT-01 and INT-02).
- ID-1 (#60, #61): API token validation, identity mapping, untrusted organization header, membership
  re-check per transaction, deny by default. Conditionally accepted by independent review (findings on #17, #18, #62).
- F-03 identity (#58, #59): Auth0 decision, ADR-0005, identity plan approved with conditions, CR-28 approved.
- FND-08 (#12, #56): organizations, users, memberships and roles; RLS enabled and forced; composite keys;
  catalog guards for future tables. FND-09 (#13, #57): tenant set per transaction from a verified
  membership; 1,000 interleaved units over 2 connections without a leak. Main CI green after both merged.
- FND-06 (#10, #46): dependency scan (OSV-Scanner, all 69 Java + 450 npm packages) and static analysis
  (Semgrep CE) in CI, each with a canary; SEC-09 verified.
- **First run on the founder's Mac (2026-12-03):** `make doctor` all green, `make up`, `make api`
  (Spring Boot 4.2.0 on Java 21 connected to PostgreSQL 17), `make web` served the status page.

## In progress (waiting for founder review)

- #63 — operator-only carrier provisioning (`provision_organization`, `fleetops_operator`); this pull request.
- ID-2 (web sign-in, server-side sessions) — next, on its own issue and branch, after this.

## Next 3 tasks

1. ID-2: web sign-in with a server-side PostgreSQL session store (founder-approved design, 4 Dec 2026).
2. INT-01 (#51): verify Samsara API access (research only; needs founder approval to contact Samsara).
3. Founder: create the Auth0 dev tenant (identity plan, section 6); needed for ID-2, not for ID-1.

## Handover / known issues

- **4 Dec 2026, main CI run 47297814538:** the backend job failed once because Maven Central answered "not found" for `spring-boot-starter-parent:4.2.0` while other jobs in the same run downloaded it. Re-run passed (8/8, 71 tests). Cause: transient repository/CDN miss on a job with an empty Maven cache. If it repeats, re-run the job first; Spring Boot is not downgraded for it.

- The repo is on the free plan: `main` is not technically protected. Follow AGENTS.md §4.
- The cloud workspace cannot reach Maven Central; Java builds are verified in GitHub Actions.
- The founder's Mac has Java 27 from Homebrew; the project needs Java 21 (`temurin@21`) alongside it.
- Web: ESLint stays on 9 and TypeScript below 6.1 until Next.js's lint plugins support newer versions (ADR-0002 still says TypeScript 5.9.3; update it in the next docs change).
- Dependabot skips TypeScript >= 6.1, ESLint 10, @types/node majors and REST Assured 7 for now (#40); REST Assured upgrade tracked in #41.
- The founder's home folder has a stray `.git` (owned by another user) and `package-lock.json`; not part of this project. Never add `/Users/harsimran` as a Git safe.directory.
