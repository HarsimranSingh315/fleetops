# FleetOps (working name) — SRS v2.4

Baseline frozen on 2 Dec 2026. Owner: Harsimran Singh (founder). Changes are made only through the change-request register (`change-requests.md`), never by editing this file.

## Status and change log

v2.3 keeps v2.2's lean scope but splits it into eight small releases (v0.1 to v1.0). It also restores the protections a real business needs before its data goes in. v2.4 is v2.3 plus the six accepted change requests below (CR-01 to CR-06). It is a proposed baseline for review: no code until it's approved.

**Principle:** think like a software company, build like an enterprise engineering team, and release like a startup: small, reliable increments validated by real customers.

| # | Change from v2.2 | Where |
| --- | --- | --- |
| 1 | Malware scanning and file content checks are required **before** any real document is accepted (moved from "second customer") | Documents |
| 2 | PostgreSQL row-level security added from v0.1, alongside application checks and tenant-safe foreign keys, with a cross-tenant test suite | Platform |
| 3 | New privacy, retention, deletion and incident-response requirements, due before any real data | Privacy |
| 4 | Internal reliability and recovery objectives restored, marked as targets, not customer SLAs | Reliability |
| 5 | The M1/M2 milestones replaced by releases v0.1 to v1.0, each testable and usable on its own | Release plan |
| 6 | Next.js + TypeScript confirmed (the Thymeleaf option is dropped); Tailwind, accessible primitives, TanStack Table and Apache PDFBox added | Technology |
| 7 | New sections: customer support, data migration, parallel operation, reconciliation and rollback | Support, Migration |
| 8 | Full financial lifecycle: factoring fees, advances, reserves, short pays, chargebacks, adjustments, credit notes | Financial lifecycle |
| 9 | Cross-border data defined as references only; no customs filing and no ELD/HOS replacement | Dispatch |
| 10 | Long-term SaaS roadmap kept separate from release scope | Vision |
| 11 | UI/UX requirements for five roles | UI/UX |
| 12 | A discovery assumption register (A-01 to A-21) | Design partner |
| 13 | Ownership, licensing, confidentiality and pilot terms | Commercial |
| 14 | Rate-con auto-extraction moved from the first pilot to the growth stage; documents are attached by hand first | Documents, roadmap |

Requirement IDs are new in v2.3 (PLT, SEC, DOC, DSP, XB, SUP, FIN, SET, PRV, REL, UX, MIG, COM). v2.2 IDs are no longer used.

### v2.4: change requests from the first outside review (2 Dec 2026)

All six were accepted, some with tighter wording. Each is now in the requirement it names.

| CR | Requirement | What changed | Decision |
| --- | --- | --- | --- |
| CR-01 | XB-02 | Reference numbers (PARS/CCN, PAPS), broker, release status and hold reason are separate fields | Accepted; still references only, no customs filing |
| CR-02 | FIN-03, XB-06 | Per-tenant tax table for GST, HST, PST or QST, set by the carrier's accountant; currency code on every amount | Accepted; FleetOps applies rates but never decides taxability |
| CR-03 | MIG-03 | Parallel-run length set per workflow (at least 5 business days); the 5-day zero-unexplained-difference rule stays | Accepted |
| CR-04 | DOC-06, DSP-10 | One offline queue for events and pages, in order, with Pending, Sending, Sent, Failed and Retry; survives restarts | Accepted |
| CR-05 | SUP-09 | Punjabi and Hindi are driver-app only; customer messages in English, French if needed | Accepted; French added as an option |
| CR-06 | D-14 | Competitor features and prices need a primary source with URL and date | Accepted |

### Review round 2: Gemini CR-07 to CR-11 and Kimi K-01 to K-18 (2 Dec 2026)

Kimi reviewed the old v2.0, so each finding was checked against this version first. Of the 23 findings, 18 led to changes (two of them only in part), 4 were already covered or no longer needed, and 1 was rejected.

| Finding | Decision | Where it landed |
| --- | --- | --- |
| CR-07 Carrier code, SCAC, filing time | Accepted | XB-07 |
| CR-08 Subtotal per currency | Accepted | XB-06 |
| CR-09 Reason codes on parallel-run differences | Accepted | MIG-04 |
| CR-10 Last error and manual retry in the offline queue | Accepted | DOC-06 |
| CR-11 Primary sources for competitor claims | Already covered | CR-06, D-14 |
| K-01 Pilot scope too big for the hours available | Already covered by the v0.1–v1.0 split; start date raised as D-16 | Release plan, D-16 |
| K-02 No identity model for a customer portal | Not needed: the portal moved to 3.x and tracking links carry no login | SUP-07 |
| K-03 Invoices must snapshot charges | Accepted | FIN-03 |
| K-04 Long offline periods | Accepted: 4-hour airplane-mode test; phone ownership added as A-21 | DOC-06, A-21 |
| K-05 No documents produced | Partly accepted: offline load sheet; invoice PDF already in FIN-06. Rejected: generating BOLs, because the shipper issues the BOL | DSP-15 |
| K-06 Sign-in abuse controls | Accepted | SEC-13 |
| K-07 Inbound webhook authentication | Accepted for v1.0 | SEC-15 |
| K-08 Booking edge cases | Accepted: half-open ranges, one constraint for bookings and out-of-service, failed readiness releases | DSP-04, DSP-14 |
| K-09 Driver vs user account | Accepted | PLT-06 |
| K-10 Suspended and closed tenants | Accepted | PLT-05 |
| K-11 Equipment eligibility | Accepted | DSP-13 |
| K-12 Communication records | Accepted | SUP-08 |
| K-13 Outbox delivery rules | Accepted | Technology baseline |
| K-14 Sequential numbers leak volume | Rejected: numbers are per tenant and seen only by its own staff; tracking links already use random tokens; invoices stay sequential for accounting | — |
| K-15 Backups from the first deployment | Already covered | REL-06, backlog #7 |
| K-16 Open problems block invoicing | Accepted | FIN-02 |
| K-17 Audit tamper resistance | Accepted (insert-only database role) | SEC-08 |
| K-18 Small items | Accepted: DST gap rule, security headers, reserved slugs, synthetic data generator. Rejected: IP allowlists (no public API yet) | DSP-02, SEC-14, REL-03 |

## Product vision and long-term roadmap

The long-term goal is an independent, multi-tenant TMS company serving Canada–US carriers. The design partner is the first customer, not the product's only user: nothing specific to one company is hard-coded.

**Positioning hypothesis (not yet validated):** a modern TMS for small and medium Canada–US carriers that connects dispatch, drivers, customer support and money, and gets a delivered load paid faster.

| Differentiator | Commercial benefit | Validated? |
| --- | --- | --- |
| Delivery-to-payment automation | Faster invoice and factoring submission; fewer missing documents | No |
| Multilingual driver experience (English, Punjabi, Hindi) | Easier driver adoption | No |
| Cross-border workflows | Less re-keying of border references | No |
| Simple onboarding and migration | Lower switching cost | No |
| Unified customer support view | Fewer repeat "where's my load" calls | No |
| Clear load profitability | Better pricing decisions | No |

Each one is tested against the design partner's current software during discovery (A-01, A-02).

**Long-term horizons, outside v0.1–v1.0 scope.** These are listed so the architecture leaves room for them. They are not commitments:

| Horizon | Possible capabilities | Starts when |
| --- | --- | --- |
| 2.x Integrations | ELD/GPS location feeds, accounting export (e.g. QuickBooks), factoring company APIs, load boards | Paying customers ask for a specific vendor |
| 2.x Automation | Rate-con and BOL field extraction, document completeness checks, suggested assignments | Manual flow is proven and data exists to test accuracy |
| 3.x Fleet and compliance | IFTA mileage by jurisdiction, maintenance schedules, document expiry alerts | Customers outgrow spreadsheets for these |
| 3.x Customer platform | Customer portal with logins, EDI, public API and webhooks | Larger shippers or brokers require them |
| 4.x Enterprise | SSO, larger fleets, data residency options, dedicated support tiers | Customers above about 100 trucks |

Architecture rule: keep extension points (outbox events, a versioned API, a tenant-configurable workflow) without building the features early.

## Release plan v0.1 to v1.0

Each release is usable and tested on its own, and the carrier switches one workflow at a time. A release ends when its gate passes, not when the month ends.

_Diagram (text version):_

| Release | Indicative dates | Scope | Gate to pass |
| --- | --- | --- | --- |
| G0 | Dec 2026 | Interviews, shadowing, design-partner agreement | Agreement signed; A-01, A-02 known |
| v0.1 | Jan–Feb 2027 | Roles, MFA, row-level security, CI, design system | Cross-tenant suite green |
| v0.2 | Mar–Apr 2027 | Loads, resources, conflict-free assignment, import | 5 days reconciled; privacy plan |
| v0.3 | May–Jun 2027 | Driver app, problems, border refs, support workspace | Support finds any load in 30 s |
| v0.4 | Jul 2027 | Secure upload, malware scan, BOL and POD capture | Malware tests pass on real docs |
| v0.5 | Aug–Sep 2027 | Invoices, credits, factoring, reserves, receivables | Matches the factor's statement |
| v0.6 | Oct 2027 | Pay rules, disputes, payroll export, profit per load | Matches payroll for 2 periods |
| v0.7 | Nov 2027 | Tracking links, status emails, Punjabi and Hindi | Links live; 3 languages tested |
| v1.0 | Winter 2027–28 | Repeatable onboarding, billing, terms, security review | First outside carrier pays |
| 2.0+ | 2028 onward | ELD, IFTA, accounting, load boards, automation | Chosen by paying customers |

The highlighted release, delivery to payment, is the main commercial bet: it should give carriers a reason to switch. Dates come from the backlog sizes and will be re-planned after v0.1.

## Design partner: facts and assumptions

Seven facts are confirmed. Twenty-one assumptions still need checking with the carrier, and each one names the release it blocks.

**Confirmed (from the founder, Dec 2026):** Canadian carrier with about 15–30 trucks; dispatch and customer support teams; already uses transportation software; freight from customers and shippers; company drivers; runs Canada–US loads; uses factoring and an ELD.

**Not yet known:** current software vendor, factoring company, ELD vendor, detailed workflows.

| ID | Assumption to check | How to check | Blocks |
| --- | --- | --- | --- |
| A-01 | Which TMS they use, what it costs, when the contract ends | Owner interview; see the invoice | v0.2 |
| A-02 | The top 3 daily pains with the current software | Shadow dispatch and accounting for a day each | v0.2 |
| A-03 | Whether brokers are a customer type, and what share of loads they send | Owner interview; last month's load list | v0.2 |
| A-04 | Load shapes: multi-stop, partials, team drivers, drop-and-hook | 20 recent loads, redacted | v0.2 |
| A-05 | Equipment types (dry van, reefer, flatbed) and trailer pooling | Asset list | v0.2 |
| A-06 | How dispatch and support split work, and the shift hours | Shadowing | v0.3 |
| A-07 | Border crossing details recorded today and who records them | Shadow a cross-border load | v0.3 |
| A-08 | Customs broker(s) used and what they need from the carrier | Ask accounting/dispatch | v0.3 |
| A-09 | How drivers send BOLs and PODs today; how often documents go missing | Driver and accounting interviews | v0.4 |
| A-10 | Drivers' phones (Android/iPhone), data plans, preferred language | Driver survey | v0.4 |
| A-11 | Factoring company, contract terms: advance %, fee schedule, reserve, recourse or not | The factoring agreement | v0.5 |
| A-12 | How the factor wants packets: portal upload, email, API | Factor's instructions | v0.5 |
| A-13 | Which loads are factored and which are billed directly | Accounting interview | v0.5 |
| A-14 | Invoice numbering, CAD/USD rules, tax treatment of cross-border freight | The carrier's accountant | v0.5 |
| A-15 | Accounting software used, and what it needs to import | Accounting interview | v0.5 |
| A-16 | Driver pay rules: per mile, percentage, hourly, extra pay, deductions, advances | Pay statements, redacted | v0.6 |
| A-17 | Pay period and who approves settlements | Accounting interview | v0.6 |
| A-18 | Which customers want tracking updates, and how (email, link, calls) | Support team interview | v0.7 |
| A-19 | Data retention needs (tax, audit, contract) | Accountant and lawyer | v0.2 |
| A-20 | Willingness to run a parallel pilot and give staff time to it | Owner agreement | v0.2 |
| A-21 | Driver phones: company-provided or the drivers' own | Owner interview | v0.3 |

The design partner's processes are a sample of one. Before v1.0, check the same assumptions with at least 5 other carriers (MIG-08).

## Platform, tenant isolation and security

Isolation is enforced in four places: the API, the database (row-level security), files and background jobs. A cross-tenant attack suite proves it on every build. All items are v0.1 unless marked.

| ID | Requirement | Acceptance |
| --- | --- | --- |
| PLT-01 | Organizations with an immutable ID, a unique slug and a status: active, suspended or closed | Two organizations can use the same load numbers without collision |
| PLT-02 | Users join organizations through memberships with roles: owner, admin, dispatcher, support, accounting, manager, driver | A user in two organizations sees only the one selected; switching is logged |
| PLT-03 | Sign-in with email and password (or a managed identity service, decision D-07); MFA required for owner, admin, accounting and manager | Removing a member ends their sessions within the access-token lifetime (≤ 15 min) |
| PLT-04 | Invitations expire after 7 days and can be used once; the last owner can't be removed without a transfer | Reused or expired invitations fail |
| SEC-01 | **API isolation:** the tenant comes from the signed-in membership, never from the request body, path or headers | Another tenant's ID in a URL returns 404, not 403; nothing reveals that the record exists |
| SEC-02 | **Database isolation:** every tenant table has `organization_id` and a PostgreSQL row-level security policy; the app connects as a role without BYPASSRLS; the tenant is set per transaction (`SET LOCAL`) | A query with no tenant set returns no rows; pooled connections never carry a tenant into the next request |
| SEC-03 | **Relationship isolation:** foreign keys between tenant tables include `organization_id` (composite keys), so a load can't point to another tenant's driver | An insert that links across tenants fails at the database |
| SEC-04 | **File isolation:** storage keys are prefixed by tenant; downloads only through signed links that expire within 5 min, issued after a permission check | Changing the key or reusing an expired link fails |
| SEC-05 | **Job and export isolation:** every job and outbox event carries its tenant; workers set the database tenant before working; exports are per tenant | A worker test with two tenants' jobs interleaved shows no leakage |
| SEC-06 | **Cross-tenant test suite:** for every endpoint, file, job and export, tenant B's user tries tenant A's data | Runs in CI on every build; any failure blocks the merge |
| SEC-07 | Permission matrix per role, deny by default; drivers see only their own loads | A test per endpoint per role |
| SEC-08 | Audit log (append-only) of sign-ins, role changes, rate changes, invoice and settlement actions, exports and support access | Normal users can't edit or delete it; no secrets or full document contents in it; the app's database role can only insert into audit tables |
| SEC-09 | Secrets in the host's secret store, never in the repo; dependency, secret and static scans in CI | CI fails on a committed secret or a critical vulnerability |
| SEC-10 | TLS everywhere, secure cookies, CSRF protection, strict input validation, rate limits on sign-in | Security tests for injection, session abuse and brute-force sign-in |
| SEC-11 | No customer data in AI tools, logs or test fixtures without written permission (COM-04) | Fixtures are synthetic; log redaction tests |
| SEC-12 \[v1.0\] | Independent security review (external tester) before the first non-family customer | Report filed; no open critical or high findings |
| PLT-05 | Tenant lifecycle: suspended = sign-in and read only, with writes, dispatch, notifications and jobs skipped and audited; closed = an export window, then deletion per PRV-05 | A suspended tenant's write gets a clear "account suspended" error; its scheduled jobs skip and log |
| PLT-06 | Driver accounts: each driver record links to one user membership, created by invitation; deactivating the driver blocks sign-in and keeps history | An invited driver sees only their own loads; a deactivated driver can't sign in; old loads still show their name |
| SEC-13 | Sign-in abuse: rate limits per account and IP, temporary lockout after repeated failures, single-use MFA recovery codes, an absolute session limit for privileged roles (e.g. 12 h) | An automated 10,000-attempt test gets no session; each recovery code works once |
| SEC-14 | Security headers and a content security policy on every response; reserved organization slugs (api, www, app, mail, admin) refused | Header scan passes; a reserved slug is rejected |
| SEC-15 \[v1.0\] | Inbound webhooks (e.g. subscription billing) are verified by signature, timestamp window and replay cache before any processing | A forged or replayed webhook is rejected and logged |

Row-level security is a second line of defence. The application checks (SEC-01) stay the first.

## Documents and malware protection

No real document is accepted until DOC-01 to DOC-05 pass (release v0.4). Before that, the pilot runs on dispatch data only, and documents stay in the carrier's current system.

| ID | Requirement | Acceptance | Rel. |
| --- | --- | --- | --- |
| DOC-01 | Allowed types only: PDF, JPEG, PNG, HEIC; max 20 MB per file and 30 pages per PDF; type checked from the file's content, not its name | A renamed .exe, a zip bomb or an oversized file is rejected with a clear message | v0.4 |
| DOC-02 | **Quarantine and scan:** uploads land in a quarantine area, are scanned (e.g. ClamAV with current signatures) and are released only when clean | The EICAR test file is blocked and logged; an unscanned file can't be downloaded or attached to an invoice | v0.4 |
| DOC-03 | **Safe processing:** PDFs are rendered or merged in a sandboxed worker with time and memory limits; images are re-encoded (metadata stripped except capture time and GPS when the policy allows); active PDF content (JavaScript, embedded files) is removed | A malformed PDF fails safely without stopping other jobs | v0.4 |
| DOC-04 | Each document has a type (rate con, BOL, POD, lumper receipt, scale ticket, customs paper, other), a load, a version, a checksum, the uploader and the upload time | Replacing a POD keeps the earlier version | v0.4 |
| DOC-05 | Document completeness per load: required types are set per customer (e.g. POD always, a lumper receipt when a lumper charge exists) | A load shows exactly which documents are missing | v0.4 |
| DOC-06 | Driver camera capture: multi-page, auto-crop. Pages and stop events share one offline queue on the phone, sent in the order created, each with an idempotency key; every item shows Pending, Sending, Sent or Failed with Retry; a failed item shows its last error in plain words and can be retried by hand | A lost connection doesn't lose or duplicate pages or events; the queue survives closing the app and restarting the phone; a 4-hour airplane-mode test sends every item exactly once and in order | v0.4 |
| DOC-07 | Office upload by drag-and-drop or email forwarding to a per-tenant address (email intake optional: D-10) | Forwarded attachments go through the same scan | v0.4 / v0.7 |
| DOC-08 | Documents follow the retention policy (PRV-04) | Purge jobs skip documents under a hold | v0.4 |

Automatic field extraction from rate cons and BOLs is postponed to the 2.x horizon. In v0.4, documents are attached by hand and checked by a person.

## Dispatch, shipment execution and cross-border

v0.2 gives dispatchers loads, resources and conflict-free assignment. v0.3 adds the driver's status updates, problems and border references.

### Loads and dispatch (v0.2)

| ID | Requirement | Acceptance |
| --- | --- | --- |
| DSP-01 | Customers (shippers and, if A-03 confirms, brokers): billing details, terms, currency, factored or direct, tax number, document rules | An inactive customer can't get new loads; its history stays readable |
| DSP-02 | Loads with customer reference, rate, currency, equipment, weight, commodity and ordered stops with appointment windows in the facility's time zone | Missing required fields block confirmation; daylight-saving tests pass, including a time in the spring-forward gap (rejected) and one in the fall-back hour (user picks which) |
| DSP-03 | Drivers, trucks and trailers with status, equipment type, home terminal and out-of-service windows | Out-of-service units can't be assigned in their window |
| DSP-04 | Assign driver, truck and trailer for a half-open UTC time range \[start, end); one PostgreSQL exclusion constraint covers both assignments and out-of-service windows | Two simultaneous overlapping bookings: exactly one succeeds; touching ranges both succeed; an out-of-service window racing an assignment: exactly one wins |
| DSP-05 | Load statuses: booked → assigned → dispatched → at pickup → loaded → at delivery → delivered → completed; cancelled with a reason; status changes are commands that can be retried | Invalid jumps are refused; repeating a command changes nothing |
| DSP-06 | Reassign with a reason, releasing the old booking in the same transaction | A failed reassignment leaves the original intact |
| DSP-07 | Dispatch board: unassigned, planned, in transit, delivered-not-billed, problems; filters and saved views | Counts match the database; updates within 30 s |
| DSP-08 | Load search by reference, customer, driver, unit, date, status, PARS/PAPS | Results respect permissions |
| DSP-13 | Equipment eligibility: equipment types for trucks and trailers, the type each load needs, and simple compatibility rules per tenant (from A-05) | A reefer load assigned a dry-van trailer is refused with a clear reason |
| DSP-14 | If a dispatch readiness check fails, the booking is released (or kept only as a visible "hold" the dispatcher chooses) and the dispatcher sees why | No resource stays booked by a failed dispatch without a visible hold |

### Shipment execution (v0.3)

| ID | Requirement | Acceptance |
| --- | --- | --- |
| DSP-09 | Driver PWA shows only the driver's current and next loads, stops, instructions and contacts | Another driver's load returns 404 |
| DSP-10 | One-tap stop events (arrived, loaded/unloaded, departed) with the event time, received time and GPS point if allowed; offline queue (built here for events, extended to documents in DOC-06) | Duplicates are ignored; late events are marked for review, never silently reorder history |
| DSP-11 | Problems: delay, breakdown, refused or damaged freight, detention, border hold; owner, priority, status, resolution | Open problems stay on the board until resolved |
| DSP-12 | Detention and layover clocks start from stop events and become proposed charges (FIN-04) | Proposed charges need approval before billing |
| DSP-15 | Driver load sheet: stops, appointment times, references and instructions kept on the phone for offline use (the shipper still issues the BOL) | After one sync, the load sheet opens in airplane mode |

### Cross-border information (v0.3)

FleetOps **records references** for border crossings. It does **not** file eManifests (ACE/ACI), make customs declarations, or replace a customs broker, an ELD or hours-of-service records.

| ID | Requirement | Acceptance |
| --- | --- | --- |
| XB-01 | Cross-border flag on a load, set automatically when stops are in both countries | A load with stops in Canada and the US is flagged |
| XB-02 | Per crossing, as separate fields: direction, port of entry, planned date and time; reference numbers (PARS or CCN into Canada, PAPS into the US); customs broker and contact; release status as entered by staff (not filed, filed, released, held) with a hold reason | Required fields can be set per tenant; a missing PARS/PAPS warns before dispatch |
| XB-03 | Crossing events (arrived at border, cleared, held) from the driver app or staff | A hold opens a problem (DSP-11) |
| XB-04 | Customs documents attach to the load (DOC-04 type "customs paper") | Visible to dispatch, support and accounting, never to the customer by default |
| XB-05 | A load with all stops in the US assigned to a Canadian unit is flagged for dispatcher review (cabotage rules to confirm with the carrier, D-12) | The warning is logged; it never silently blocks |
| XB-06 | CAD and USD kept in their own currency, with the currency code shown on every amount on loads, invoices, reports and exports; FX rates are recorded only when a user enters one, with its date and source; a load, invoice or settlement holding both currencies shows a subtotal for each | No automatic conversion in totals |
| XB-07 | Carrier codes stored once per tenant (CBSA carrier code, US SCAC) and shown on cross-border loads; per crossing, the eManifest filing time vs planned arrival, as entered by staff | Support can see filing-to-arrival time on a held load |

## Customer support workflows

Support staff should answer "where's my load?" in under 30 seconds without asking dispatch. v0.3 builds the internal workspace; v0.7 adds customer-facing links and notifications.

| ID | Requirement | Acceptance | Rel. |
| --- | --- | --- | --- |
| SUP-01 | Search any load by customer reference, PO, BOL number, PARS/PAPS, our load number, or customer name and date | The first result opens the load timeline | v0.3 |
| SUP-02 | Shipment timeline: status, stop events, the last known location and its age, problems, documents a customer may see | Location older than 2 hours is labelled "stale" with its time | v0.3 |
| SUP-03 | Contact log per load and customer: calls, emails, notes, with who and when | Notes are marked internal or shareable; internal notes never reach the customer | v0.3 |
| SUP-04 | Customer cases: a question or complaint with category, owner, due time, status and linked loads | Overdue cases are highlighted; closing one needs a resolution note | v0.3 |
| SUP-05 | Handoff to dispatch: a support user can flag a load for dispatch with a message | Dispatch sees it on the board until acknowledged | v0.3 |
| SUP-06 | Customer-safe view: what a customer may see (status, ETA as entered, approved documents) | Driver phone numbers, pay and internal notes are never shown | v0.3 |
| SUP-07 | Secure tracking link per load: read-only, expires (default 7 days after delivery), can be revoked | An expired or revoked link shows nothing; every view is logged | v0.7 |
| SUP-08 | Status emails for selected events (picked up, delayed, delivered), per customer, from durable jobs | Each send is stored as a communication record with a dedup key; one event never sends two emails; a failed send is visible and retried | v0.7 |
| SUP-09 | Customer message templates in English; French added if a customer needs it (A-18). Punjabi and Hindi apply to the driver app only, not to customer messages | Staff can preview before sending | v0.7 |

A customer portal with logins is in the 3.x horizon.

## Financial lifecycle

Release v0.5 tracks every dollar from approved charge to cash in the bank, for factored and direct-billed loads. Money moves only through recorded events, never through edits.

_Diagram (text version):_ Delivered (documents complete) → Invoice issued (approved charges) → **Factored?**
- **Yes:** Packet to factor (invoice + documents) → Advance received (advance minus fee) → Reserve held until customer pays → paid: Reserve released (minus short pay) · not paid in time: Chargeback (if recourse applies)
- **No:** Customer pays us on payment terms → Payment applied (full or short pay) → Short pay handled (adjustment or credit)

Factoring terms differ by contract (A-11), so advance rates, fees, reserves and recourse are settings per factoring agreement, not fixed rules.

### Charges and invoices

| ID | Requirement | Acceptance |
| --- | --- | --- |
| FIN-01 | Charges per load: line haul, fuel surcharge, accessorials (detention, layover, lumper, extra stop, tolls, border fees), each with type, amount, currency, taxable flag, status (proposed, approved, rejected) | Only approved charges are billed |
| FIN-02 | Invoice readiness: delivered, POD and required documents present (DOC-05), all charges approved, no open critical problem on the load (a manager can override with a reason) | The "ready to bill" queue states the reason a load isn't ready |
| FIN-03 | Invoices: tenant-unique number from a configurable sequence, currency, tax lines from a per-tenant tax table (GST, HST, PST or QST by province, with rates and effective dates entered and approved by the carrier's accountant; FleetOps never decides whether a charge is taxable or zero-rated, A-14), due date from terms | Two issue attempts at once produce one invoice; issuing copies the approved charges into locked invoice lines, so a charge edited during or after issue never changes the issued invoice; amounts are `NUMERIC` with an explicit rounding rule |
| FIN-04 | Detention and other proposed charges from DSP-12 need accounting approval | Approval is logged with the user |
| FIN-05 | Issued invoices are immutable; corrections use a credit note (full or partial) and, if needed, a reissued invoice linked to the original | The balance of original + credits + reissue reconciles |
| FIN-06 | Invoice PDF with the carrier's branding | Matches the stored amounts exactly |

### Factoring

| ID | Requirement | Acceptance |
| --- | --- | --- |
| FIN-07 | Factoring agreement per tenant: factor name, advance %, fee schedule (flat, % or by days outstanding), reserve %, recourse period, required documents, submission method | A schedule can't be submitted without a matching agreement |
| FIN-08 | Factoring packet per invoice: invoice + rate con + BOL + POD + required extras, in the factor's order, as one PDF; schedule of invoices per batch | A packet with a missing document can't be created |
| FIN-09 | Schedule statuses: draft → submitted → accepted (per invoice) or rejected with a reason | A rejected invoice returns to the ready-to-bill queue |
| FIN-10 | Advance received: record the amount funded, the fee, and the reserve held, per invoice | Advance + fee + reserve = invoice amount, or the difference is flagged |
| FIN-11 | Reserve release: when the factor reports the customer paid, record the reserve paid out, minus any short pay or extra fee | The reserve balance per invoice and per factor reconciles to the factor's statement |
| FIN-12 | Chargebacks (recourse): an unpaid invoice charged back by the factor is recorded, the receivable moves back to the carrier, and the advance owed is tracked | A chargeback reopens collection; nothing is deleted |

### Direct payments and accounting

| ID | Requirement | Acceptance |
| --- | --- | --- |
| FIN-13 | Payments received directly: apply full, partial or over-payment to one or more invoices | Applied amounts never exceed the open balance; over-payment becomes a credit |
| FIN-14 | Short pays and adjustments: reason codes (disputed accessorial, damage claim, rate dispute), a credit note or write-off with an approver | Write-offs over a set amount need manager approval |
| FIN-15 | Receivables aging by customer and currency; export of invoices, payments and fees for the accounting system (format from A-15) | Export totals equal FleetOps totals; re-export doesn't create duplicates |

FleetOps is not a general ledger and doesn't move money. It records what happened and reconciles it.

## Driver settlements and profitability

Release v0.6 calculates what each company driver earned for a pay period from completed loads. FleetOps produces an approved settlement statement and an export for payroll. It is **not** a payroll system: it does no tax withholding, CPP/EI or pay stubs for government reporting.

| ID | Requirement | Acceptance |
| --- | --- | --- |
| SET-01 | Pay rules per driver, with effective dates: per loaded mile, per total mile, % of line haul, flat per load, hourly; plus extra pay (stops, detention, layover, border crossing, tarping) | A rule change applies only to loads after its effective date |
| SET-02 | Mileage source recorded per load: dispatcher-entered or a routing estimate (provider decision D-11); ELD miles later (2.x) | The pay line shows which source was used |
| SET-03 | Advances, reimbursements (receipts attached) and deductions (e.g. equipment damage per company policy) with a reason and approver | A deduction without an approver can't be included |
| SET-04 | Pay period (weekly or bi-weekly, A-17): draft → reviewed → approved → exported → paid (marked) | An approved settlement is locked; changes go into a correction line in the next period |
| SET-05 | Driver view of their own statement, with lines per load | A driver sees only their own statements |
| SET-06 | Disputes: the driver or accounting opens a dispute on a line; resolution is recorded | An open dispute is visible on approval |
| SET-07 | Export a CSV for the payroll provider (format decided at A-17) | Totals in the export equal the approved statements |
| SET-08 | Profit per load: revenue (by currency) minus driver pay, fuel and tolls if entered, and factoring fees | Missing cost inputs show as "incomplete", never as 0 |
| SET-09 | Manager report: revenue, cost and margin by customer, lane, truck and driver for a date range | Totals reconcile to invoices and settlements; CAD and USD are kept separate |

Pay rules must follow the carrier's agreements and employment law. FleetOps calculates, and a person approves.

## Privacy, retention, deletion and incident response

These apply before the first real record enters the system (gate G2, with v0.2). Legal-hold automation and self-service privacy requests can wait for v1.0. The policies themselves must exist on day one.

| ID | Requirement | Acceptance | Rel. |
| --- | --- | --- | --- |
| PRV-01 | Data inventory: what personal data is stored (drivers, customer contacts, staff), why, where, and who can see it | A one-page inventory, approved by the carrier | v0.2 |
| PRV-02 | Collect the minimum: no driver SIN, licence or passport numbers in v0.x; location only during active loads and only if the driver's consent is recorded | A schema review finds no unneeded personal fields | v0.2 |
| PRV-03 | Privacy notice for drivers and staff explaining location, photos and documents | Shown and accepted at first sign-in | v0.3 |
| PRV-04 | Retention schedule per record type, with a default of 7 years for financial records (to confirm, A-19) and short periods for location history | Purge jobs follow the schedule and log what they remove | v0.4 |
| PRV-05 | Deletion and export: a tenant can export all its data, and on closure its data is deleted after an agreed window, backups included as they age out | Export holds only that tenant's data; deletion is logged | v0.2 (export), v1.0 (closure) |
| PRV-06 | Access requests: a documented manual process to give a person their data or correct it within 30 days | A process document plus a test run | v0.3 |
| PRV-07 | Incident response plan: severity levels, who decides, containment steps, evidence kept, customer notice timing, the founder's 24/7 contact | A tabletop exercise done and written up before the pilot | v0.2 |
| PRV-08 | Breach assessment: record every incident and decide whether to report it to the customer and to the Privacy Commissioner, with legal advice | An incident log exists | v0.2 |
| PRV-09 | Subprocessors list (hosting, email, storage, scanning, error monitoring) shared with each customer | List kept current; the customer is told of changes | v0.2 |
| PRV-10 | Cross-border data: hosting region stated in the customer agreement (Canadian region preferred) | Agreement states the region | v0.2 |

This section is not legal advice. A privacy lawyer reviews the notice, the retention schedule and the agreement before v1.0 (D-08).

## Reliability and recovery objectives

These are internal engineering targets measured from v0.2. They are not promises to customers. A contractual SLA is decided only at v1.0 (D-09), after three months of measured data.

| ID | Objective | Target | How it's measured |
| --- | --- | --- | --- |
| REL-01 | API response time, common reads | p95 under 500 ms at pilot load | Load test per release + production metrics |
| REL-02 | API response time, ordinary writes | p95 under 800 ms at pilot load | Same |
| REL-03 | Pilot load profile | 30 trucks, 10 office users and 30 drivers at once, per tenant | k6 scenario with data from the synthetic data generator (built in v0.1) |
| REL-04 | Dispatch board freshness | Changes visible within 30 s | End-to-end test |
| REL-05 | Availability during the carrier's business hours | 99.5% monthly (internal target) | External uptime monitor |
| REL-06 | Recovery point objective | Under 24 hours at v0.2; under 1 hour by v1.0 (point-in-time recovery) | Backup logs |
| REL-07 | Recovery time objective | Under 4 hours | Measured in a restore drill each release |
| REL-08 | Restore drill | Before the pilot and then quarterly: restore to a separate environment, compare counts and money totals | Written drill report |
| REL-09 | Integrity invariants | 0 double-booked resources, 0 duplicate invoices, 0 cross-tenant reads, 0 settlement total mismatches | Nightly reconciliation job; alert on any non-zero |
| REL-10 | Release quality | 0 open critical defects at release | Defect tracker |
| REL-11 | Monitoring | Health checks, structured logs with a correlation ID, error alerts to the founder's phone, a status note for the carrier | A simulated failure raises an alert within 5 min |
| REL-12 | Degraded mode | If file storage or email is down, dispatch keeps working and the failed jobs retry | Fault-injection test |

The founder is the only on-call person until there's a team. Response times for incidents are agreed with the design partner in the pilot agreement (COM-06).

## UI/UX requirements by role

Each role gets its own workspace built around its main job, from one shared design system. Clickable prototypes are tested with real users from the design partner before each workspace is built (UX-01).

### Rules for every screen

| ID | Requirement |
| --- | --- |
| UX-01 | Prototype first: each workspace is tested with at least 2 real users from the carrier before build; 4 of 5 key tasks finished without help |
| UX-02 | Original design system (v0.1): colour tokens with meaning (status, warning, error), a type scale, spacing, components; no copied competitor screens |
| UX-03 | WCAG 2.2 AA: keyboard access, visible focus, labels, contrast; status shown by text plus colour, never colour alone |
| UX-04 | Every screen designs its loading, empty, error, no-permission, stale-data and offline states |
| UX-05 | Errors say what happened and what to do next; risky actions (cancel a load, issue an invoice, approve a settlement) show a confirmation that names the record |
| UX-06 | Dates and times always show the time zone; money always shows the currency |
| UX-07 | Global search (Ctrl/Cmd+K) across loads, customers, drivers and units the user may see |
| UX-08 | Dense tables: sort, filter, saved views, chosen columns, CSV export where permitted |
| UX-09 | Desktop first for office roles (1280 px and up, usable at 1024); mobile first for drivers (from 360 px) |

### Workspaces

| Role | Main job | Must-have screens and interactions | Release |
| --- | --- | --- | --- |
| Dispatcher | Cover every load with the right driver and equipment, and spot trouble early | Board with queues (unassigned, today, in transit, problems); assignment drawer showing availability and conflicts with the reason; load detail with stop timeline; keyboard shortcuts for assign, next load and search | v0.2–v0.3 |
| Customer support | Answer status questions fast and own customer cases | Search-first home; load timeline with location age; contact log; cases queue with due times; flag-to-dispatch | v0.3 |
| Accounting | Turn delivered loads into cash, and pay drivers | "Ready to bill" queue with missing-document reasons; invoice preview; factoring batches with status; reserve and short-pay view; settlements review and approval | v0.5–v0.6 |
| Manager / owner | See whether the business is healthy and act on exceptions | Weekly summary (loads, revenue by currency, delivered-not-billed, unpaid, open problems); profit per load; user and role admin; audit log | v0.6 (reports), v0.1 (admin) |
| Driver | Do the trip and send paperwork with as few taps as possible, while parked | Today's load; stop cards with big buttons; scan BOL/POD; upload queue with sent/pending/failed; English, Punjabi, Hindi; works on a weak signal | v0.3–v0.4, languages v0.7 |
| Org admin | Set up the company and its people | Company settings, invitations, roles, document rules per customer, data export | v0.1–v0.2 |

The driver app gives no instruction to use the phone while driving; every action assumes the truck is parked.

### Prototype screen inventory (for UX-01)

The first prototypes cover 12 screens across five workspaces. Each one is tested with real users before its release is built.

| Screen | Workspace | What it must show | Requirements | Release |
| --- | --- | --- | --- | --- |
| D1 Dispatch board | Dispatcher | Queue tabs (unassigned, today, in transit, problems), filters, Ctrl/Cmd+K search, dense rows with currency, cross-border flag and warning badges | DSP-07, XB-01, XB-05, UX-07, UX-08 | v0.2 |
| D2 Assignment drawer | Dispatcher | Availability of driver, truck and trailer, the exact conflict reason, assign and reassign-with-reason | DSP-04, DSP-06, UX-06 | v0.2 |
| D3 Load and border detail | Dispatcher | Stops in facility time, status actions, crossing references, problems and detention | DSP-05, XB-02, DSP-11, DSP-12 | v0.3 |
| S1 Support home | Support | Search by load, PO, BOL, PARS/PAPS or customer; open and overdue cases | SUP-01, SUP-04 | v0.3 |
| S2 Load timeline | Support | Events in order, location age with a "stale" label, contact log, customer-safe preview, flag to dispatch | SUP-02, SUP-03, SUP-05, SUP-06 | v0.3 |
| A1 Ready to bill | Accounting | Loads by readiness with the exact blocker, charge approval, invoice preview | FIN-01, FIN-02, FIN-04, FIN-06, DOC-05 | v0.5 |
| A2 Factoring and receivables | Accounting | Schedules, advance, fee, reserve, short pay and chargeback per invoice; aging by currency | FIN-07–FIN-15 | v0.5 |
| A3 Settlements | Accounting | Pay period review, lines per load, disputes, approval, export | SET-01–SET-07 | v0.6 |
| M1 Business overview | Manager | Weekly figures by currency, profit per load, lane, customer, driver and truck; missing costs shown as "incomplete" | SET-08, SET-09 | v0.6 |
| M2 People and audit | Manager / admin | Invitations and roles, confirmations that name the record, audit log viewer | PLT-02–PLT-04, UX-05, SEC-08 | v0.1 |
| DR1 Current load | Driver | Stop cards with large buttons, border events, report a problem, queue status always visible | DSP-09–DSP-11, XB-03, UX-09 | v0.3 |
| DR2 Scan documents | Driver | Multi-page capture, document type, offline queue, language switch (v0.7) | DOC-04, DOC-06 | v0.4 |

The review combined factoring and settlements on one screen. Here they're split into A2 and A3, because different people use them at different times.

## Migration, parallel operation and rollback

The carrier keeps its current software running until each workflow has passed a parallel run. Switching happens one workflow at a time (dispatch, then documents, then billing, then settlements), never in one big cut-over.

| ID | Requirement | Acceptance | Rel. |
| --- | --- | --- | --- |
| MIG-01 | Import customers, drivers, trucks, trailers and open loads from CSV (from the current TMS export), with a preview, row-level errors and a dry run | Re-running an import creates no duplicates; a mapping file is saved per source system | v0.2 |
| MIG-02 | Each imported record keeps its source system ID | Any record can be traced back to its source | v0.2 |
| MIG-03 | Parallel run per workflow: every load is entered in both systems; the length is set per workflow in the pilot plan (at least 5 business days) and the run ends only when MIG-04 is met | A daily comparison report: loads, statuses, charges, documents | v0.2 onward |
| MIG-04 | Reconciliation: counts and money totals (by currency) compared with the old system each day; every difference has an owner and a reason code (timing cutoff, not yet entered, currency or rounding, old-system lag, real error) | The cut-over needs 5 business days in a row with no unexplained difference | v0.2 onward |
| MIG-05 | Cut-over checklist per workflow, signed by the carrier's owner: trained users, reconciliation passed, rollback rehearsed | No workflow goes live without a signed checklist | each release |
| MIG-06 | Rollback: export the data entered since cut-over in a format the old system or a spreadsheet can take; the old system stays licensed until 30 days after the last cut-over | The rollback export is tested during the parallel run | each release |
| MIG-07 | Training: a 1-page guide and a 30-minute session per role, in English, Punjabi or Hindi on request | Each user signs off on the guide | each release |
| MIG-08 | Repeatability: the import and onboarding steps are written so a second carrier can follow them; before v1.0 they're tested with at least 5 other carriers' sample exports | Onboarding time is measured for each new carrier | v1.0 |
| MIG-09 | Schema changes: every database migration has a tested forward path and either a rollback script or a documented forward fix; each is rehearsed on a copy of production | CI runs migrations on an empty database and a copy of the last backup | v0.1 onward |

## Technology baseline and quality gates

The baseline is one Spring Boot modular monolith, one PostgreSQL database and one Next.js web app (with the driver PWA inside it). There's no Kubernetes, Kafka, Redis or microservices until a measured need appears.

| Layer | Choice |
| --- | --- |
| Backend | Java 21, Spring Boot, Spring Security, Spring Data JPA; modules: platform, dispatch, execution, documents, billing, settlements, support |
| Database | PostgreSQL 16+, Flyway migrations, row-level security, exclusion constraints, `NUMERIC` money |
| Web and driver app | Next.js, React, TypeScript, Tailwind CSS, accessible component primitives, TanStack Table; driver PWA with an IndexedDB offline queue |
| Identity | Spring Security with MFA, or a managed identity service (D-07) |
| Files | Private S3-compatible storage; ClamAV scanning in a worker |
| PDF | Apache PDFBox for packets, invoices and settlement statements |
| Background work | Transactional outbox table + scheduled workers in the same app; at-least-once delivery, idempotent consumers, order kept per record only, versioned event payloads |
| Hosting | Managed container hosting + managed PostgreSQL with point-in-time recovery, Canadian region preferred (D-06) |
| Observability | Structured logs, metrics, error monitoring, external uptime checks |
| CI/CD | GitHub Actions, private repository, protected main branch, required reviews and checks |

### Test strategy

| Layer | Tools | Covers |
| --- | --- | --- |
| Unit | JUnit 5, Mockito | Status rules, pay rules, money, tax and FX handling |
| Integration | Testcontainers (real PostgreSQL) | Row-level security, exclusion constraints, idempotency, migrations |
| API | REST Assured | Every endpoint × role, the cross-tenant suite (SEC-06), error contracts |
| Browser | Playwright | Key flows per workspace, accessibility checks, offline driver queue |
| Performance | k6 | REL-01 to REL-04 at pilot load |
| Security | Dependency, secret and static scans; OWASP ZAP baseline on staging | SEC-09, SEC-10 |
| Manual | Exploratory sessions, UX tests with real users | UX-01 |

**Release gate (every version):** CI green; every requirement in the release has a passing test whose name starts with its ID; cross-tenant suite green; restore drill done (REL-08); no open critical or high defects; migration rehearsed; user acceptance signed by the carrier for the workflows going live; release notes written. Evidence is stored with the commit SHA. Never mark a test as passed without running it.

## Commercial pilot, ownership and confidentiality

A signed design-partner agreement is gate G0. No real carrier data enters the system before it. A lawyer reviews the agreement (D-08).

| ID | Requirement | Before |
| --- | --- | --- |
| COM-01 | **IP ownership:** the founder (or the founder's company) owns the software, code, designs and improvements, including ideas from the carrier's feedback | G0 |
| COM-02 | **Licence:** the carrier gets a non-exclusive, non-transferable right to use the hosted service; free during the pilot, then a discounted price for an agreed period (D-03) | G0 |
| COM-03 | **Customer data:** the carrier owns its data; the founder processes it only to provide the service; export at any time; deletion on exit (PRV-05) | G0 |
| COM-04 | **Confidentiality:** both sides keep each other's information confidential; no carrier data in AI tools, demos or marketing without written OK; screenshots only with synthetic data | G0 |
| COM-05 | **Reference rights:** whether the carrier's name can be used as a reference, and when | G0 |
| COM-06 | **Pilot terms:** scope per release, staff time the carrier provides, parallel-run duration, incident response hours, how either side can stop the pilot | G0 |
| COM-07 | **Liability:** pilot software is provided "as is" with limits, and the carrier keeps its current system during parallel runs (MIG-06) | G0 |
| COM-08 | **Business set-up:** register the business (sole proprietorship or corporation, accountant's advice) and get liability insurance before the first paid contract | v1.0 |
| COM-09 | **Name:** replace "FleetOps", which other companies already use; check Canadian trademarks and domains first (D-01) | Before any branding spend |
| COM-10 | **Standard terms:** terms of service, privacy policy and data processing terms for outside customers | v1.0 |

On a CV or LinkedIn, list only work that is signed and running: "Founder & Software Engineer" for the founder's own product.

## Prioritized release backlog

32 epics in build order. Sizes are rough estimates for one developer at about 15–20 hours a week (S = under 1 week, M = 1–2 weeks, L = 3–4 weeks), to be re-estimated after v0.1.

| # | Epic | Release | Requirements | Depends on | Size |
| --- | --- | --- | --- | --- | --- |
| 1 | Discovery interviews and shadowing | G0 | A-01–A-20 | — | M |
| 2 | Design-partner agreement signed | G0 | COM-01–COM-07 | 1 | S |
| 3 | Repo, CI, environments, secret store | v0.1 | SEC-09, MIG-09 | — | S |
| 4 | Organizations, memberships, roles, MFA, invitations | v0.1 | PLT-01–PLT-04, SEC-07 | 3 | M |
| 5 | Tenant isolation: RLS, composite FKs, tenant context in jobs | v0.1 | SEC-01–SEC-05 | 4 | M |
| 6 | Cross-tenant test suite in CI | v0.1 | SEC-06 | 5 | S |
| 7 | Audit log, monitoring, backups | v0.1 | SEC-08, REL-11, REL-06 | 3 | S |
| 8 | Design system and app shell | v0.1 | UX-02–UX-09 | 3 | M |
| 9 | Dispatcher prototype tested with users | v0.2 | UX-01 | 1, 8 | S |
| 10 | Customers, drivers, trucks, trailers | v0.2 | DSP-01, DSP-03 | 5 | M |
| 11 | Loads and stops with time zones | v0.2 | DSP-02, DSP-05 | 10 | M |
| 12 | Assignment with exclusion constraint, reassignment | v0.2 | DSP-04, DSP-06 | 11 | M |
| 13 | Dispatch board and search | v0.2 | DSP-07, DSP-08 | 12 | M |
| 14 | CSV import, source IDs, data export | v0.2 | MIG-01, MIG-02, PRV-05 | 10 | M |
| 15 | Privacy inventory, incident plan, subprocessors, tabletop | v0.2 | PRV-01, PRV-02, PRV-07–PRV-10 | 2 | S |
| 16 | Restore drill and parallel-run reconciliation for dispatch | v0.2 | REL-08, MIG-03–MIG-07 | 13, 14 | S |
| 17 | Driver PWA: loads and stop events, offline queue | v0.3 | DSP-09, DSP-10 | 13 | L |
| 18 | Problems, detention clocks | v0.3 | DSP-11, DSP-12 | 17 | M |
| 19 | Cross-border references | v0.3 | XB-01–XB-06 | 11 | M |
| 20 | Support workspace: search, timeline, contacts, cases | v0.3 | SUP-01–SUP-06, PRV-03, PRV-06 | 17 | M |
| 21 | Secure upload: type checks, quarantine, ClamAV, safe PDF | v0.4 | DOC-01–DOC-03 | 5 | M |
| 22 | Document model, completeness rules, retention | v0.4 | DOC-04, DOC-05, DOC-08, PRV-04 | 21 | M |
| 23 | Driver camera capture | v0.4 | DOC-06, DOC-07 | 17, 21 | L |
| 24 | Charges, approvals, invoices, credit notes | v0.5 | FIN-01–FIN-06 | 22 | L |
| 25 | Factoring packets, schedules, funding, reserves, short pays | v0.5 | FIN-07–FIN-12 | 24 | L |
| 26 | Direct payments, receivables, accounting export | v0.5 | FIN-13–FIN-15 | 24 | M |
| 27 | Pay rules, settlements, disputes, payroll export | v0.6 | SET-01–SET-07 | 17, 24 | L |
| 28 | Profit per load and manager reports | v0.6 | SET-08, SET-09 | 27 | M |
| 29 | Tracking links, status emails, templates | v0.7 | SUP-07–SUP-09 | 20 | M |
| 30 | Punjabi and Hindi driver app | v0.7 | UX (driver) | 23 | M |
| 31 | Onboarding repeatable with 5 outside carriers | v1.0 | MIG-08, PRV-05 | 16 | M |
| 32 | Billing, terms, external security review, insurance | v1.0 | COM-08–COM-10, SEC-12, D-09 | 31 | L |

If a slip happens, cut scope inside a release; never skip a gate.

## Unresolved business decisions

Sixteen decisions are open. The first five block G0 or v0.1, so they get settled in December.

| ID | Decision | Owner | Needed by |
| --- | --- | --- | --- |
| D-01 | New product name, checked against Canadian trademarks and domains | Founder | Before any branding |
| D-02 | Whether to stay a sole proprietor or incorporate, and when | Founder + accountant | Before the first paid contract |
| D-03 | Pilot price and post-pilot discount for the design partner | Founder + carrier owner | G0 |
| D-04 | Who signs for the carrier, and who is its day-to-day product contact | Carrier owner | G0 |
| D-05 | Which workflow is worth switching first, if dispatch isn't the biggest pain (from A-02) | Founder + carrier | G0 |
| D-06 | Hosting provider and region (Canadian region preferred), within budget | Founder | v0.1 |
| D-07 | Spring Security with MFA vs a managed identity service | Founder | v0.1 |
| D-08 | Lawyer for the agreement, privacy notice and retention schedule | Founder | G0 (agreement), v1.0 (rest) |
| D-09 | Whether to offer a contractual SLA at v1.0, and at what level | Founder | v1.0 |
| D-10 | Whether email intake of documents (DOC-07) is in v0.4 or v0.7 | Founder + accounting | v0.4 |
| D-11 | Mileage source for pay and profit: entered, a routing provider, or later the ELD | Founder + carrier | v0.6 |
| D-12 | How cabotage and border rules are reflected in warnings, confirmed with the carrier and its customs broker | Carrier | v0.3 |
| D-13 | Factoring integration: packet email/upload only, or the factor's API later | Founder + factor | v0.5 |
| D-14 | Target segment for v1.0 (10–50 trucks, Canada–US) confirmed or changed after 5 outside carrier interviews; competitor features and prices count only with a primary source (official page or document, with URL and date) | Founder | v1.0 |
| D-15 | Public pricing model (per truck, per user or tiers) | Founder | v1.0 |
| D-16 | When coding starts: January 2027 (alongside NPower), or after NPower ends on 26 Mar 2027 | Founder | Now: it moves every release date |

## Review assignments

Gemini takes market research and UX. Kimi takes the financial rules and isolation. Neither rewrites the SRS. Their findings come back as numbered change requests against the IDs here, and the founder decides.

**Gemini: market and UX research.** Use the prompt you already drafted, with two additions:

```text
Use SRS v2.4 as the baseline. Write every finding as a change request: SRS ID, proposed change, evidence (URL and date) or "hypothesis". Focus the UX blueprint on the five workspaces in the UI/UX section and on the gaps that matter to Canada–US carriers of 10–50 trucks. Mark anything about a competitor that you could not confirm from an official source.
```

**Kimi: financial and isolation review.**

```text
You are an independent reviewer of financial integrity and multi-tenant security for a trucking TMS. Read SRS v2.4, especially the financial lifecycle, the settlements, and the platform and tenant isolation sections.

1. Find gaps or contradictions in invoice, credit note, factoring advance, fee, reserve, short-pay and chargeback rules, and in driver settlements. Give a concrete example with numbers for each problem.
2. Find ways tenant data could leak through the API, row-level security, foreign keys, files, jobs, exports or logs.
3. For each finding: ID, SRS requirement, severity, failure scenario, proposed fix, and a test that would catch it.
Do not write code. Do not invent facts about specific factoring companies; say when a rule depends on the contract.
```

**Implementation:** no code until v2.4 is approved, A-01 and A-02 are answered, and the agreement (COM-01 to COM-07) is signed.
