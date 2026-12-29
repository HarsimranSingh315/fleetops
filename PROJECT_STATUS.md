# Project status

_Update this file at the end of every session that changes something. Keep it short; link to issues._

**Execution tracker: issue #94.** Its latest tracker comment lists completed, in-progress, blocked and deferred
work, pending founder decisions, child issues, PRs, CI evidence and the next task. Start there.

**Last updated:** 2026-12-29 by Claude (cloud workspace), uploader hidden with restricted documents (#196)
**Current phase:** business workflows on synthetic data (CR-26): WF-01 to WF-03 merged and run on the Mac;
WF-04 (prepare an invoice) in progress, in slices (#94): A1 to A4.2, rate confirmations, the action-required list and work ownership on main; review fixes (#163), the UX-01 testing package (#164) and the permission and workspace proposals (#165) on main; financial read permissions (#166), per-charge actions (G-7, #167), search (G-6, #168) and eligible assignees (G-5, #169) on main; CI fix (#171), G-5 performance (#172) and the proposed frontend architecture (#173) on main; no UX-01 session run yet. Platform foundation (B1–B5) items still open are listed below.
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
| Identity vendor chosen (F-03) | Done | Auth0 (ADR-0005). Free dev tenant exists; no paid plan without approval |
| Hosting provider chosen (F-04) | Open | Needed by B5 (#25 is labelled `blocked`); no spend without approval |

## Done

- B1 repository foundation (#1). FND-23 (#27): labels and issues #5–#28 (issue number = FND number + 4).
- B2 running skeleton: FND-03 API (#29), FND-04 web shell (#32), FND-05 + FND-24 local environment (#33),
  CI actions on newest versions (#40), clone line-ending fix (#43), friendlier `make api` and
  Next.js fixes (#44), TypeScript 6.0.3 (#42, Dependabot), VS Code tasks and debug settings (#45).
- FND-07 (#11, #47): database roles `fleetops_owner` / `fleetops_app` / `fleetops_readonly` (ADR-0004).
  The founder recreates `.env` once after pulling (README).
- Provisioning (#63, #64): operator-only `provision_organization` and `fleetops_operator`.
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

- ID-2 (#65) is done: website sign-in with server-side PostgreSQL sessions (ADR-0018, `fleetops_web` role).
  PRs #66, #67 and #68 are merged (4 Dec 2026). The founder signed in on the Mac with the Auth0 dev tenant
  and a provisioned synthetic "Demo Carrier" (owner). Founder decision 4 Dec 2026: "sign out on every
  device" revokes the refresh tokens of FleetOps sessions only.
- ID-3 (#17, FND-13, PLT-04) is done: ID-3a (PR #69), ID-3b (PR #70) and the wrong-person follow-up
  (PR #71) merged on 5 Dec 2026. The founder ran the whole flow on the Mac with the Auth0 dev tenant and
  Mailpit: invite, email, "Set up my login", sign in, accept (synthetic test address).
- ID-4 (#19 FND-15, #14 FND-10; SEC-07, SEC-06) is done: PR #72 merged on 5 Dec 2026 after the
  independent review fix (the target membership is locked before its roles are read).
- FND-14 (#18, PLT-05) is done: PR #73 merged on 5 Dec 2026. The operator suspends, reactivates or
  closes an organization with `scripts/organization-status.sh` and a reason
  ([procedure](docs/engineering/operations/organization-status.md)). Suspended = sign in and read only;
  closed is final.
- FND-16 (#20, SEC-08) is done: PR #74 and the review follow-up PR #75 merged on 5 Dec 2026 ("sign out
  on every device" commits and audits locally before calling Auth0). The audit log is append-only under
  normal database permissions. It records sign-ins and sign-outs (who and when only), invitations, role
  changes, removals, operator actions and refused writes, with no free text, and only the operator reads
  it for now ([procedure](docs/engineering/operations/audit-log.md)).
- FND-11 (#15, CR-14) is done: PR #76 merged on 5 Dec 2026. One idempotency mechanism for critical
  commands (ADR-0007), shown on "create invitation"; keys expire after 7 days and the operator purges them
  with `scripts/purge-idempotency-keys.sh` ([procedure](docs/engineering/operations/idempotency-keys.md)).
  Known limit: an email handed to the mail server before a database rollback can't be undone. Review
  follow-up PR #77 merged on 5 Dec 2026 (canonical fingerprint; ADR-0007 marked Accepted).
- FND-17 (#21; SEC-10, SEC-13, SEC-14) is done: PR #78 merged on 5 Dec 2026, approved for local use.
  Rate limits on sign-in and invitation entry points (website, PostgreSQL counters with keyed hashes),
  a trust boundary for the client address (`apps/web/server.mjs`), a strict nonce CSP and security
  headers on every website and API answer, and reserved organization slugs
  ([procedure](docs/engineering/operations/sign-in-protection.md)). Staging needs a verified proxy
  boundary first (checklist on FND-21, #25).
- **First workflow (WF-01, #81), founder direction 5 Dec 2026:** a dispatcher books a synthetic freight order,
  which creates its load, then finds it on a dispatch board, locally on the Mac. Staging is deferred, and
  the provider, budget and Auth0 staging plan stay undecided. Milestone 1 also needs a second
  organization that can't see it. Both gates are passed (6 Dec 2026): the partner approved the workflow
  with no extra field ([partner check](docs/discovery/2026-12-06-wf01-partner-check.md)), and the founder
  accepted [ADR-0009](docs/adr/0009-order-and-load.md) (order reference, one linked load, stops with
  sequence and a location label) and approved CR-29.
- Local note: another project's Grafana container on port 3000 made `localhost:3000` answer from both
  programs; stop it before `make web` (README troubleshooting).
- **FND-18 (#22) minimal app shell, merged 6 Dec 2026 (PR #83; founder checked `/dispatch` on the Mac):** signed-in
  layout with the organization switch, a left navigation (Dispatch board, Account), the existing Account
  page, an empty Dispatch board at `/dispatch`, skip link, visible focus, axe and keyboard tests. Public pages
  keep their own header. The stop form, sortable table and time/currency formatters moved to WF-01 (#81).

## Next tasks

**Workflow order (founder, 6 Dec 2026).** One workflow at a time, each usable on the Mac before the next.
The local demo of each one decides the next; hosting, Samsara and AI extraction stay out of the way.

| Order | Workflow | What proves it works |
| --- | --- | --- |
| 1. WF-01 (#81) | Enter an order and find its load: a confirmed order, its planned load, pickup and delivery stops, in one save | A dispatcher in company A finds it on the board; company B can't see or change it; retrying the save creates one load |
| 2 | Dispatch a load: assign a driver and equipment, then dispatch | The dispatcher sees what's assigned and what needs attention; a conflicting assignment is refused |
| 3 | Complete delivery: record delivery, attach proof of delivery | An office user finds the delivery evidence and sees what's missing |
| 4 | Prepare an invoice: review charges and POD, issue the invoice, prepare the factoring packet | Accounting traces the invoice to the load and reconciles the packet with the expected amount |
| 5 | Track payment and settlements | Accounting can explain what was billed, received and paid out |

Step 2 starts only if the dispatcher confirms in the WF-01 demo that assignment is their next bottleneck.

1. Founder: confirm Auth0 Brute-force Protection and Suspicious IP Throttling are on in the dev tenant
   (Security → Attack Protection). (#17, #14 and #28 were closed with evidence on 5 Dec 2026.)
2. WF-01 (#81) is merged and demoed on the Mac (6 Dec 2026). **WF-02 (#87), assign a driver and a truck, is
   merged (PR #88, 6 Dec 2026)** before the partner's answer; the founder chose to keep it and fix forward.
   One exclusion constraint over half-open bookings (K-08), an organization time zone, a seed script for
   synthetic drivers and trucks, and the side panel on the board (ADR-0019). **Follow-up #89 (merged, PR #90):** the
   database enforces that each reservation has exactly its own driver and truck bookings, and shown times come
   from the API with an explicit UTC offset (Alberta Time, UTC-06:00). Further WF-02 work waits for the
   partner's answer. #89 merged (PR #90, 10 Dec 2026).
3. **WF-03 (#91), complete delivery: built and merged** (slice A PR #92, slice B PR #93, 10 Dec 2026). Dispatch,
   arrival and departure at each stop, delivered; proof of delivery with ClamAV scanning, type from content and
   versions (ADR-0020). The founder ran the whole journey on the Mac on 12 Dec 2026 with a synthetic load. Not
   yet: HEIC and the 30-page PDF limit (DOC-03), other document types, the driver's camera (DOC-06). Partner
   feedback on WF-02 and WF-03 is still pending; no partner acceptance is implied.
4. **Operations → billing (tracker #94).** Earlier checkpoint (75a56408; push CI run 49481630398
   passed on the first attempt: 8/8 jobs, 1,007 backend tests, 46 + 2 end-to-end tests): A1 to A4.2, the A4.1
   migration fix (#150), rate confirmations for accounting (#152), the action-required list (G-1, #155, #160), named load
   owner and per-item assignment (#153: #161, #163), the workspace plan (#149), screen spec v2 (#162), the UX-01 testing
   package with prototype v6 (#164), the permission and workspace proposals (#165), financial read permissions
   (ADR-0028 step 1, #166), per-charge actions (G-7, #167), search (G-6, #168), eligible assignees and names (G-5,
   #169), status (#170).
   **Migration exception:** the in-place correction of V202612122000 is a one-time pre-main exception, accepted by
   the founder (no persistent database applied the old version). Never edit a migration that reached main or any
   persistent database (recorded in ADR-0025).
   **Rule:** every independent PR targets `main`; a PR is based on another branch only when it needs code that isn't
   on main yet, and says so at the top. After each merge, check the files on main.
   **Founder decisions, 14 Dec 2026:** ADR-0028 step 1 approved with **zero change** to anyone's access; ADR-0027
   approved **for prototype testing only**; G-5, G-6 and G-7 approved to build.
   **Private beta checkpoint (15 Dec 2026)** — Verified all three merges on `main` at `e229937f`.
   [Combined main CI](https://github.com/HarsimranSingh315/fleetops/actions/runs/49485990116) passed all eight jobs with 1,008 backend tests, 46 browser smoke tests and 2 rate-limit tests.
   - #171 CI reliability: the end-to-end sign-in server no longer binds port 443 (own loopback address and a NAT rule
     to 127.0.0.1:9443; same issuer, certificate and TLS checks). PR run 49482611830 passed all eight jobs.
   - #172 G-5 performance: a load's facts are read once per request and every candidate is judged against them; a new
     query-count test requires the same count for a small office and one with 80 more people (CI run 49483154041:
     8/8, 1,008 tests).
   - #173 documents the proposed frontend architecture (ADR-0029), including the shell, components, API contracts and G-8.
     PR run 49483920581 passed all eight jobs. The production workspace is still pending UX-01 and founder approval.
   **Known today (written down, not changed):** dispatchers can read every charge amount through the charge reads
   (now `charges.read`, same roles), and every office role, including manager and support, can download rate
   confirmations and receipts (now `documents.financial.read`, same roles). Who keeps them is ADR-0028 step 2.
   **Repository is temporarily public** (founder, 12 Dec 2026) because private Actions minutes ran out. A private CI
   arrangement is needed before any real carrier information enters the repository or the pilot.
   **Founder decisions, 12 Dec 2026:** billing holds (#142); rate confirmations by accounting (#152); named load owner
   and per-item assignment with role fallback (#153); assigners are owner, admin and manager, and other office roles
   claim; load owner set by owner, admin, manager and dispatcher; a returning blocker keeps its person while they are
   active; due dates and reminders later, after carrier testing.
   **Decisions open:** ADR-0029 (frontend architecture) and G-8 (`/me` gives the caller's membership ID and
   permissions); ADR-0028 step 2 (who may read charge amounts and financial documents; carrier input from
   UX-01); ADR-0027 for production (after the manager comparison); the frontend plan's architecture (server-first, URL
   state, route handlers); default action-required priorities and problem types (carrier validation); a sole-manager
   release exception (only if a carrier needs it).
   **Pending carrier validation:** release rule (#100), corrections (#101), charge types, approvers, detention terms,
   which charges need which documents (#117, #121, #135, #140), problem types (#142), the workspace and Action
   Required screen (UX-01, #104). **No UX-01 session has been run.**
   **Design (not production):** the UX-01 kit (#176) and the Dispatch Desk preview (#177) are on main. The Dispatch
   Desk is the visual reference for every module ([design-reference.md](docs/ux/design-reference.md)). Two preview
   bugs found by Codex (estimate shown as actual delivery time; next stop before pickup) are fixed in the preview with
   regression checks ([component map](docs/ux/dispatch-desk-component-map.md)). The post-UX-01 backlog PB-01 to PB-10
   is a proposal ([production-ui-backlog.md](docs/engineering/production-ui-backlog.md)). v6 stays the tested
   prototype.
   **16 Dec 2026:** the founder reports UX-01 **passed** (recorded on #104 as the founder's report; score sheets and
   findings not yet shared). Founder authorized PB-01 (app shell) then PB-02 (Action Required). PB-01 merged (#185, #186: CI screenshot
   evidence, long names, role switching). **PB-02 Action Required workspace merged (#187)**; review corrections merged (#188); money display fix in review; PB-02b (charges, problems,
   documents, customer and terms) comes next, before PB-03 (founder decision, 17 Dec) on the existing API,
   with synthetic work seeded through the API in CI; gaps in [pb-02-action-required.md](docs/engineering/pb-02-action-required.md).
   **29 Dec 2026 (#196):** founder decision: the uploader is hidden with the file details of a restricted
   financial document. Still open for the founder: a role beside the uploader, and names of people who left (today
   "a former team member").
   **20 Dec 2026 (night):** #194 merged (main 1b764fe). Two separate PRs in review: upload reliability (typed charge
   and problem forms kept through an upload; upload controls locked while a file is sending; interrupted and
   unconfirmed uploads retried with the same key) and "uploaded by" (DOC-04: the document list returns each
   version's uploader from its own row, and the version history names them ("a former team member" once they leave);
   no role shown, because roles are not recorded per upload).
   **20 Dec 2026 (later):** #192 and #193 merged (main a145208). PB-02b.3 documents and evidence in review: upload
   documents and receipts (drag and drop, progress, checks, retry) from the charges and problems pages, versions and
   replacement, details and download, the upload chosen as evidence. Content preview waits for DOC-03 (ADR-0021).
   **20 Dec 2026:** #191 merged. In review: #192 (refused forms tied to their own load and tab; the #190
   expired-session question closed: a test-tool quirk, and the server refuses ended or missing sessions) and the
   PB-02b.2 problems-and-billing-holds PR (problems page per load and in the panel: report, change, resolve, cancel,
   release a hold by someone other than the person who set it, history).
   **19 Dec 2026:** #189 and #190 merged. Charge management in review: enter new charges on the load's charge page
   with fitting evidence (stop, recorded period, reference, a document already on the load), a possible-duplicate
   warning that needs a reason to override, and evidence replacement when revising or changing a charge. Frontend
   only, on the existing charge API.
   **18 Dec 2026:** PB-02b.1 charge decisions in review (#190), with the Codex P0/P1 corrections: charges ten at a
   time with "Show more" and a count (no charge hidden), the blocker's own charges first, a load-level charge page
   (`/charges/{loadId}`, linked from the dispatch board and the panel) so a rejected charge stays reachable after its
   blocker is gone, the terms version carried from the screen so changed terms are never adopted silently, one
   decision button plus an optional "open the next charge" choice, evidence first, no ADR text on screen, and a wider,
   sticky desktop panel. Money display fix in review (#189). ADR-0030 records Codex's agreed-rate recommendations
   (documentation only, pending founder and carrier confirmation).
   **Next task:** founder review of the upload-reliability and "uploaded by" PRs; then PB-02b.4 (customer and
   terms), the DOC-03 plan (#102), PB-03,
   PB-04. No invoicing before A-14 (tax) is confirmed.
5. Staging is deferred until after the local demo (founder, 5 Dec 2026). The hosting comparison is merged as
   a reference ([hosting-comparison.md](docs/engineering/hosting-comparison.md)); provider, monthly cap,
   Auth0 staging plan and FND-21 Step 2 stay undecided.
   Queued: FND-20 (#24) full synthetic data generator, FND-19 (#23) audit viewer, scale fixtures.
6. INT-01 (#51): verify Samsara API access (research only; needs founder approval to contact Samsara).

## Handover / known issues

- **Staging prerequisites** (checklist on FND-21, #25, from the FND-16 and FND-17 reviews): the web origin
  reachable only through the trusted proxy and the API only privately; the edge sanitizes forwarded address
  headers; `FLEETOPS_TRUSTED_PROXIES` equals the real chain; the limiter tested through the deployed path;
  Auth0 Attack Protection on in the staging tenant; the reserved-slug check before migrating a populated
  database; an alert on `AUDIT_WRITE_FAILED`.
- The website now always starts through `apps/web/server.mjs` (`npm run dev`, `npm start`, `make web`).

- **4 Dec 2026, main CI run 47297814538:** the backend job failed once because Maven Central answered "not found" for `spring-boot-starter-parent:4.2.0` while other jobs in the same run downloaded it. Re-run passed (8/8, 71 tests). Cause: transient repository/CDN miss on a job with an empty Maven cache. If it repeats, re-run the job first; Spring Boot is not downgraded for it.

- **ID-2 known limits (ADR-0018):** logout is a `GET`; disabling a FleetOps account does not revoke Auth0
  refresh tokens; back-channel logout is not on the free Auth0 plan. Staging and production need their own
  Auth0 tenants, and the free plan allows only one: a plan decision for the founder before staging.
- The first ID-2 CI runs never exercised token refresh: the test sign-in server issued no refresh tokens
  (oidc-provider drops `offline_access` without a consent prompt). Fixed: it now always issues them, rotates
  them on every use, and CI uses 30-second access tokens so every request refreshes.
- In the cloud workspace the e2e sign-in server runs as `oidc.fleetops.test` on port 443 (the Auth0 SDK
  refuses ports and `localhost`); CI adds the hosts entry and a throwaway certificate.

- The repo is on the free plan: `main` is not technically protected. Follow AGENTS.md §4.
- The cloud workspace cannot reach Maven Central; Java builds are verified in GitHub Actions.
- The founder's Mac has Java 27 from Homebrew; the project needs Java 21 (`temurin@21`) alongside it.
- Web: ESLint stays on 9 and TypeScript below 6.1 until Next.js's lint plugins support newer versions (ADR-0002 still says TypeScript 5.9.3; update it in the next docs change).
- Dependabot skips TypeScript >= 6.1, ESLint 10, @types/node majors and REST Assured 7 for now (#40); REST Assured upgrade tracked in #41.
- The founder's home folder has a stray `.git` (owned by another user) and `package-lock.json`; not part of this project. Never add `/Users/harsimran` as a Git safe.directory.
