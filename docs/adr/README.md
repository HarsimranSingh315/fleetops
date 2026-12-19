# Architecture decision records

An ADR records one significant technical decision: the context, the decision, the options rejected,
and the consequences. The register below comes from the approved planning pack
(`docs/requirements/planning-pack-g0-v0.1.md`). Each decision gets its own file
(`NNNN-short-title.md`, from `0000-template.md`) when the issue that implements it starts, so the
file records what was actually built, including exact versions.

Status values: **Proposed** (agreed direction, file not yet written) · **Accepted** (file written,
implemented) · **Pending** (waits for evidence or a vendor choice) · **Superseded** (replaced by a later ADR).

| ADR | Decision | Status | Waits for / implemented by |
| --- | --- | --- | --- |
| 001 | One modular monolith: Spring Boot API + Next.js web app; no microservices, Kafka, Kubernetes or Redis until a measured need | Proposed | FND-03, FND-04 |
| 002 | Java 21, Spring Boot (latest stable line supporting Java 21, pinned exactly), Maven wrapper; Next.js + TypeScript + Tailwind + accessible primitives + TanStack Table | Accepted ([0002](0002-technology-versions.md)) | FND-03 (#7), FND-04 (#8) |
| 003 | PostgreSQL + Flyway; UUID keys; tenant-scoped business numbers; `NUMERIC(19,4)` money + currency; `timestamptz` UTC + IANA facility zone; optimistic locking | Proposed; first applied in FND-08 (UUID keys, `timestamptz`, `version` column) | FND-08 (#12); money and business numbers with v0.2 |
| 004 | Tenant isolation: owner / app / read-only database roles; RLS enabled and forced; deny when tenant unset; `SET LOCAL` per transaction; composite foreign keys | Accepted for roles ([0004](0004-tenant-isolation-database-roles.md)); RLS and tenant context Proposed | FND-07 (#11); FND-08, FND-09 |
| 005 | Managed OIDC identity service for sign-in, MFA, reset, lockout; the app keeps memberships and roles | Accepted: Auth0 ([0005](0005-managed-identity-auth0.md)) | ID-1 to ID-6 ([identity plan](../engineering/identity-plan.md)) |
| 006 | Managed containers + managed PostgreSQL with point-in-time recovery + S3-compatible storage, Canadian region preferred | Pending (F-04) | Priced comparison at FND-21 |
| 007 | One idempotency contract (planning pack, CR-14) as shared infrastructure | Accepted ([0007](0007-idempotency-contract.md)) | FND-11 (#15, PR #76) |
| 008 | Separate state machine per object, each with a transition table in code and tests | Proposed | v0.2 |
| 009 | Freight order and load are separate entities; 1 order → 1 load until A-04 says otherwise | Accepted ([0009](0009-order-and-load.md)), 6 Dec 2026: order/load/stop model for WF-01 Milestone 1 | WF-01 (#81), v0.2 |
| 010 | Driver app as a PWA with an offline queue; at-least-once sending + idempotent processing | Moved later (CR-25): Samsara fleets use the Samsara Driver App | Experiment F-05 when the FleetOps driver app comes back |
| 011 | Transactional outbox + in-app workers; at-least-once; idempotent consumers; order per aggregate only | Proposed | First async feature |
| 012 | Malware scanning with ClamAV in a separate worker container | Pending (cost check); scanning inside the request for local and CI since [0020](0020-proof-of-delivery-storage-and-scanning.md) | Before v0.4 |
| 013 | REST + OpenAPI generated from code; RFC 9457 problem details with correlation ID; 404 for other tenants' records | Proposed | FND-03 |
| 014 | Web app reaches the API through a server-side layer; tokens only in httpOnly cookies | Proposed (server-side layer since FND-04; sign-in cookie since ID-2). One narrow exception: [0018](0018-web-session-store.md) | FND-04, FND-12 |
| 015 | Testing stack: JUnit 5, Mockito, Testcontainers PostgreSQL, REST Assured, Playwright, k6; test names start with requirement IDs | Proposed | FND-03 |
| 017 | Provider-independent fleet/ELD integration boundary; Samsara first; FleetOps is the system of record; works without a provider | Proposed ([0017](0017-fleet-provider-integration-boundary.md)); implementation blocked | INT-01 (#51) verify access; INT-02 (#52) approve |
| 018 | Server-side web sessions in PostgreSQL (`web_session` schema, `fleetops_web` role); the only direct database access from Next.js | Accepted ([0018](0018-web-session-store.md)); pending independent review of ID-2 | ID-2 (#65) |
| 019 | Driver and truck assignment: separate assignment lifecycle, one exclusion constraint over half-open bookings (K-08), organization time zone | Accepted ([0019](0019-driver-and-truck-assignment.md)), 6 Dec 2026 | WF-02 (#87), v0.2 |
| 020 | Proof of delivery: quarantine, ClamAV scan before storing, type from content, versions kept; local disk store behind an interface | Accepted ([0020](0020-proof-of-delivery-storage-and-scanning.md)), 9 Dec 2026 | WF-03 slice B (#91) |
| 021 | Safe document processing: isolated worker (process per job), PDF rendering with Apache PDFBox, image re-encoding, HEIC via libheif, limits, originals kept | **Accepted in direction** ([0021](0021-safe-document-processing.md)), 12 Dec 2026; not implemented; HEIC disabled pending clearance (#123) | #102, before FIN-08 |
| 022 | Stop-event corrections: append-only corrections with reason, `loads.correct`, effective times, refused after invoicing | **Proposed** ([0022](0022-stop-event-corrections.md)), 12 Dec 2026; carrier validation pending | #101, CR-31 |
| 023 | Charge lines: separate propose / approve / override / issue permissions, exact decimals rounded once, explicit currency, user-entered taxable flag; no self-approval (audited sole-approver policy), duplicate review, lifecycle where rejected/voided never block | **Accepted in direction** ([0023](0023-charges.md)), 12 Dec 2026, synthetic development; refinements proposed (#121); carrier validation pending | #117, #121, WF-04 A3 |
| 024 | Commercial terms per order: insert-only versions referencing the customer revision; amendments with reasons; locked by an issued invoice; readiness reads the order's terms | **Accepted in direction** ([0024](0024-order-commercial-terms.md)), founder, 12 Dec 2026; implementation #120 | #120, CR-32, WF-04 A2.1 |
| 025 | Problems, disputes and billing holds: one problem record per load with an explicit billing impact (hold / none), database state machine and history, hold release with a reason (`billing.hold_release`) | **Proposed** ([0025](0025-problems-and-billing-holds.md)), 12 Dec 2026; carrier validation pending | #142, WF-04 A4 |
| 026 | Work ownership: default load owner and per-item assignment by stable item ID; assignment → load owner → roles; assign (owner, admin, manager), claim (office roles); never grants permissions; history and audit | **Accepted in direction** ([0026](0026-work-ownership.md)), founder, 12 Dec 2026 | #153 |
| 027 | `billing.blockers.read`: managers see billing blockers and route them (assign to someone who can act) without amounts, totals, charge IDs, billing-item reasons or any new action | **Approved for prototype testing only** ([0027](0027-billing-blockers-read.md)), founder 14 Dec 2026; production decision after UX-01 | #104, #153 |
| 028 | Financial read authorization: `charges.read` and `documents.financial.read` split from write and view permissions, first granted exactly as today; then founder decisions on dispatchers, managers and support | **Step 1 accepted** ([0028](0028-financial-read-authorization.md)), founder 14 Dec 2026, no access change; step 2 proposed | #104, [financial-visibility.md](../engineering/financial-visibility.md) |
| 029 | Production frontend architecture for the Private Beta: server-first, URL state, same-origin route handlers, API as the only permission source, no optimistic money updates, in-repo components under the strict CSP | **Proposed** ([0029](0029-frontend-architecture.md)), 15 Dec 2026; production screens wait for UX-01 | #104, #94 |
| 030 | Agreed rates as versioned lines of the order's commercial terms; the API compares charges with them; never invented or read from PDFs without a person confirming | **Proposed** ([0030](0030-agreed-rates.md)), 18 Dec 2026; nothing built | #94 |
| 016 | One coding agent per branch; every change by pull request with CI and founder review; no agent approves its own work | Accepted | `AGENTS.md`, `CONTRIBUTING.md` |
