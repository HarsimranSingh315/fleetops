# FleetOps (working name) — G0 and v0.1 planning pack

Adopted 2 Dec 2026. Owner: Harsimran Singh (founder). This file is the change-request register for SRS v2.4 (CR-12 to CR-23) and the G0/v0.1 plan. New change requests are added here with the next CR number.

## Status and what blocks what

The SRS v2.4 doc, as it stands on 2 Dec 2026 (including review round 2), is now the frozen baseline. From now on, every change is a numbered change request in this pack, not an edit to the SRS. Decision: **conditional GO** for discovery and planning. No application code until G0 passes.

**Founding principle:** think like a software company, build like an enterprise engineering team, and release like a startup: small, reliable increments validated by real customers.

| Gate | Blocked by | What must be true to pass |
| --- | --- | --- |
| **G0** discovery | CR-12, CR-22 (pilot terms part), F-01, F-05, F-06, F-08, F-11 | A-01 and A-02 answered; first workflow chosen from evidence (CR-12); design-partner agreement signed, including fallback and support terms (CR-22); prototype tested |
| **v0.1** platform | CR-13, CR-14, CR-23 | Database roles and RLS design approved (CR-13); idempotency contract approved (CR-14); every v0.1 issue traced to a requirement and a test (CR-23) |
| **v0.2** first workflow | CR-15, CR-16, CR-17 | Domain model with orders, loads and separate state machines approved before the first business schema |
| **First real data** (pilot) | CR-22 | Fallback procedures written and rehearsed with the carrier |
| **v0.3 / v0.4** driver app | CR-20 | Offline experiment on Android and iPhone done (can run during G0 as a throwaway spike, F-05) |
| **v0.5** billing | CR-17, CR-18, CR-19 | Currency, factoring and override rules built in and tested |
| **v0.6** settlements | CR-21 | Pay-rule snapshots, duplicate prevention and corrections built in; deduction rules checked by the carrier's payroll or employment adviser |

If discovery picks delivery-to-payment as the first workflow (CR-12), the order of v0.2 to v0.5 changes. Secure documents (DOC-01 to DOC-05) then move ahead of dispatch, because real documents can't be accepted without them.

**Decision, 2 Dec 2026:** the founder and the carrier's owner agreed to start now and adjust as they go. v0.1 (the platform foundation) starts immediately, because it uses no customer data and doesn't depend on discovery answers. Discovery (A-01, A-02 and the sessions) runs in parallel. Two rules still hold: no real carrier data before a short written agreement (ownership and data, COM-01 to COM-04), and no pilot before the fallback plan (CR-22).

## Change-request register

Market research and the founder's decisions of 4 Dec 2026 added CR-24 to CR-27 at the end of the table. Strategy: FleetOps is an independent transportation SaaS platform that works with Samsara, Motive, Geotab, other providers, or manual workflows; the first carrier is a design partner, not the boundary of the product, and market research does not replace customer validation; the research is in [FleetOps market research: Samsara and carrier problems](https://claude.ai/artifact/15Vgazk4TxTpW7FDJvVttM).

All 12 audit findings are accepted. Two of them, CR-12 and CR-20, accept the finding but leave its outcome to evidence: discovery for CR-12, an experiment for CR-20. Details for each are in the sections below.

| CR | Change | SRS IDs affected | Blocks | Resolution |
| --- | --- | --- | --- | --- |
| CR-12 | Test the delivery-to-payment idea in December with a clickable prototype and hand-made factoring packets; the first workflow is picked from evidence and may run alongside the current TMS | D-05, release plan, UX-01 | G0 | Tested in session 5 of the G0 discovery guide; D-05 picks the first workflow |
| CR-13 | Database isolation hardening: runtime role doesn't own tables, FORCE ROW LEVEL SECURITY, separate migration credentials, tenant context per transaction, cross-tenant concurrency tests | SEC-01–SEC-06 | v0.1 | ADR-004; issues FND-07 to FND-10 |
| CR-14 | One idempotency contract for all critical commands | DSP-04–06, DOC-06, FIN-03, FIN-08–13, SET-04 | v0.1 (contract), each release (use) | Idempotency section; ADR-007; issue FND-11 |
| CR-15 | Separate state machines for shipment, assignment, documents, invoice, receivable, factoring, settlement | DSP-05, DOC-05, FIN-\*, SET-04 | v0.2 | State machines section; ADR-008 |
| CR-16 | Freight order and load as separate entities; 1 order = 1 load in early releases | DSP-01, DSP-02 | v0.2 | ADR-009; consolidation waits for A-04 |
| CR-17 | One currency per invoice, payment and settlement; loads may mix; combined reports only with an explicit FX rate | XB-06, FIN-03, FIN-13, SET-04, SET-08 | v0.2 (load money fields), v0.5 | Financial rules section; replaces the "both currencies" wording in XB-06 |
| CR-18 | Factoring records gross advance, fee, net cash, reserve, adjustments, rejections, batch funding, chargebacks as separate transactions | FIN-07–FIN-12 | v0.5 | Financial rules section |
| CR-19 | Overrides allowed only for listed conditions; integrity and security checks can never be overridden | FIN-02, DOC-05 | v0.5 | Override table in financial rules |
| CR-20 | Offline PWA proven by an experiment on Android and iPhone; at-least-once sending plus idempotent processing, never "exactly once" | DSP-10, DOC-06, DSP-15 | v0.3 (experiment before) | ADR-010 (pending experiment); acceptance criteria extended |
| CR-21 | Settlement integrity: pay-rule snapshots, duplicate prevention, corrections linked to the original line, mileage units, payroll export IDs and provider acceptance | SET-01–SET-07 | v0.6 | Financial rules section |
| CR-22 | Realistic support for a one-person company: fallback per failure, no 24/7 promise | REL-11, COM-06, PRV-07 | G0 (terms), first real data (rehearsal) | Support section |
| CR-23 | Full traceability matrix; fix release dependency conflicts; map new requirements to epics | All | v0.1 | Traceability section; matrix kept as `docs/requirements/traceability.csv` |
| CR-24 | **Approved with conditions, 4 Dec 2026.** Samsara is the first fleet-management/ELD integration, built behind a provider-independent integration boundary. No Samsara-specific data models in core business modules; FleetOps stays the system of record for its orders, loads, money and customer workflows, and keeps working without Samsara (manual workflow). Implementation waits until API access is verified and the integration contract is approved | Dispatch, documents, execution, settlement epics | v0.2 onward | ADR-017 (Proposed); INT-01 (#51) verify access; INT-02 (#52) approve contract |
| CR-25 | **Approved with modification, 4 Dec 2026.** The FleetOps driver app moves to a later release and stays on the roadmap. It will support load management, documents, expenses, settlements, communication and carriers on different ELD providers. Samsara fleets use the Samsara Driver App first | DSP-10, DOC-06, DSP-15 (via CR-20) | Later release (to be set) | ADR-010 and CR-20 move later; DRV-01 (#54) |
| CR-26 | **Approved for synthetic-data development only, 4 Dec 2026.** Business features may be built and tested with synthetic data under the founder's mutual understanding with the design partner. Before any real company or driver data is processed: written authorization covering data handling, integration access, confidentiality, intellectual property and pilot responsibilities | COM-01–COM-04 | v0.2 start (synthetic); real data (written authorization) | AGENTS.md section 8 updated |
| CR-27 | **Approved in principle, 4 Dec 2026.** Support Canada–US cross-border workflows and shipment references. Validate the actual required fields and filing responsibilities before implementation. FleetOps is never represented as a certified customs filing system | Execution, billing epics | v0.2 data model, after validation | XB-01 (#53) |
| CR-28 | **Approved with conditions, 4 Dec 2026.** Clarifies SEC-01 (the frozen SRS text is not edited; this entry is the change). The web server may send the *selected* organization to the API in an organization-selection header. The header is untrusted input, whatever its origin: the user comes only from a validated access token; the API checks account status, active membership, organization lifecycle status and operation permissions before any tenant work; tenant context is never set from the header alone; refusals look the same (404); direct API calls that bypass the web app are tested; nested calls can't change user or organization; membership is re-checked inside each business transaction so a concurrent revocation can't slip through | SEC-01 | ID-1 (#60) | ADR-0004 part 3, ADR-0005, identity plan |
| CR-29 | **Approved, 6 Dec 2026** (founder, after the partner check). Clarifies DSP-05 (the frozen SRS text is not edited; this entry is the change). DSP-05 lists one status sequence (booked → assigned → dispatched → at pickup → loaded → at delivery → delivered → completed). Under CR-15 these are separate lifecycles: the order and the load each have their own states; "assigned" belongs to the assignment lifecycle (DSP-03, DSP-04); "at pickup", "loaded" and "at delivery" are stop events (v0.3). Screens may combine them for display. The first slice gives the order and the load one initial state each: order `confirmed`, load `planned` (founder choice, 6 Dec 2026; ADR-0009). The load starts at *planned*, not the shipment table's *Booked*, because assignment and dispatch come later | DSP-05, DSP-03, DSP-04 | v0.2 (WF-01) | ADR-0009 (Accepted) |
| CR-30 | **Part 1 approved, 12 Dec 2026 (founder). Part 2 pending: founder and dispatch partner (#94).** Clarifies DSP-10 and the assignment lifecycle (CR-15). *Part 1:* a stop-event time before or after the assignment window is saved with a visible warning, not refused (trucks are often early or late); the event form is filled in with the current time, computed by the API in the organization's zone, and can be changed. After delivery, the board says the driver and truck stay booked until the window ends, instead of "Dispatched". *Part 2 (open):* when a delivered load's driver and truck become free: automatically at the final departure, or when the dispatcher releases them (after drop-off, cleaning or repositioning). Until decided, bookings last to the end of the window. Availability is never inferred from POD. A ready implementation of the automatic option waits on branch `wip/95-release-at-delivery`, not merged | DSP-05, DSP-10, DSP-04 | v0.3 (WF-03 follow-up, #95) | #94, #95 |
| CR-31 | **Proposed, 12 Dec 2026; roles and reasons approved by the founder (revised the same day: reasons are incorrect time, incorrect date, time-zone error, delayed driver report, verified evidence, other with explanation; wrong-stop is a separate void-and-re-record workflow; stale forms refused); carrier validation pending; not yet approved for build.** Clarifies DSP-10 and the stop-event lifecycle (CR-15). A wrong stop-event time is fixed by an appended, audited correction, never by editing: the original event stays; each correction records who, when, previous time, corrected time and a required reason. The effective time (latest correction, else the original) is what the board, readiness and detention use. Corrections keep the order of the load's events and never change the load's status. New permission `loads.correct` for owner, admin, manager and dispatcher. After an invoice is issued for the load, dispatch corrections are refused and an accounting workflow takes over (designed with WF-04 C) | DSP-10, SEC-07, SEC-08, FIN-02, FIN-05 | v0.3 follow-up (#101) | ADR-0022 (Proposed) |
| CR-32 | **Approved for synthetic development, 12 Dec 2026 (founder, #120).** Clarifies FIN-01, FIN-02 and FIN-05. The commercial terms of an order (customer, billing currency, payment terms, required documents) are fixed per order in insert-only versions that point at the customer-profile version they came from. A later profile change never changes an existing order by itself; changing one order's terms is an amendment with a permission, a reason and the current version, and every earlier version is kept. Readiness uses the order's terms, not the live profile, and shows an informational note when the profile changed afterwards. Terms used by an issued invoice are locked (slice C). Orders without a customer keep none; orders that got a customer before this change need a review before their terms count (no history is invented). Amendments need `orders.terms` (owner, accounting) | FIN-01, FIN-02, FIN-05, CR-14, CR-17 | v0.2 WF-04 A2.1 (#120) | ADR-0024 (Proposed) |

## Release dependencies and traceability (CR-23)

Five cross-release conflicts are resolved by deferring the dependent part, not by moving the release. The nine requirements added in review round 2 are now mapped to backlog epics.

### Dependency conflicts

| Conflict | Resolution |
| --- | --- |
| Dispatch search (DSP-08, v0.2) includes PARS/PAPS, but border data arrives in v0.3 | Border fields join search in v0.3 |
| Customer support (SUP-02, SUP-06, v0.3) shows documents, but secure upload arrives in v0.4 | Document visibility in support starts in v0.4; v0.3 shows "documents in current system" |
| Detention clocks (DSP-12, v0.3) create charges, but charge approval arrives in v0.5 | v0.3 records detention as operational events only; charges are created from them in v0.5 |
| Dispatch board (DSP-07, v0.2) has a "delivered-not-billed" queue before billing exists | Until v0.5 it's labelled "delivered" with billing status "in current system" |
| Problems block invoicing (FIN-02) before invoices exist | Applies from v0.5; until then no check |

### New requirements mapped to backlog epics

| Requirement | Release | Epic (SRS backlog #) |
| --- | --- | --- |
| PLT-05 Tenant lifecycle | v0.1 | 4 |
| PLT-06 Driver accounts | v0.2 | 10 |
| SEC-13 Sign-in abuse | v0.1 | 4 |
| SEC-14 Headers, CSP, reserved slugs | v0.1 | 3, 4 |
| SEC-15 Inbound webhooks | v1.0 | 32 |
| DSP-13 Equipment eligibility | v0.2 | 10, 12 |
| DSP-14 Failed readiness releases booking | v0.2 | 12 |
| DSP-15 Offline load sheet | v0.3 | 17 |
| XB-07 Carrier codes, filing time | v0.3 | 19 |

### The traceability matrix

The full matrix lives in the repository as `docs/requirements/traceability.csv`, one row per requirement:

```csv
requirement_id,release,epic,issue,test_ids,evidence,status
SEC-02,v0.1,5,FND-08,"SEC02_queryWithoutTenantReturnsNoRows;SEC02_poolDoesNotLeakTenant",ci-run-url,planned
```

Rules: CI fails if a requirement in the current release has no issue or no test ID; status moves planned → in progress → verified only with an evidence link. It's created as issue FND-02, before any feature work.

## State machines and domain model (CR-15, CR-16)

A delivered load can still have missing documents, an open invoice, a reserve held by the factor and an unpaid driver at the same time. So each of these keeps its own state, instead of one giant load status.

_Diagram (text version), normal paths only:_

| Object | States |
| --- | --- |
| Shipment | Booked → Dispatched → In transit → Delivered → Completed (or cancelled) |
| Assignment | Unassigned → Reserved → Active → Released (released if dispatch fails) |
| Documents | Missing → Received → Scanned clean → Verified (or rejected) |
| Invoice | Draft → Issued → Credited (reissued after a credit) |
| Receivable | Open → Part paid → Paid (or written off) |
| Factoring | Submitted → Funded → Reserve held → Reconciled (or rejected, charged back) |
| Driver settlement | Draft → Reviewed → Approved → Exported → Paid (fixes go in the next period) |

Rules for every state machine:

- Transitions happen only through named commands (e.g. `issueInvoice`), each checked against a transition table in code, never by setting a status field directly.
- Every transition is recorded with who, when and why; repeating a command is a no-op (idempotency contract).
- Cross-machine rules are explicit, e.g. an invoice can move to Issued only if the shipment is Delivered and the documents are Verified (or an allowed override, CR-19).

**Orders vs loads (CR-16).** A freight order is the customer's request: who, what, when, the price. A load is the operational movement: stops, assignment and events. Charges attach to the order; events attach to the load. Early releases enforce exactly one load per order. Splits and consolidation wait for A-04 evidence and a new ADR.

| Entity | Purpose | Release |
| --- | --- | --- |
| Freight order | Customer request, reference, agreed rate and currency | v0.2 |
| Load | Operational movement of the freight | v0.2 |
| Stop | Pickup, delivery or border activity with a facility time zone | v0.2 |
| Assignment | Driver, truck and trailer for a half-open time range | v0.2 |
| Shipment event | Something that happened (arrived, loaded, held at border) | v0.3 |
| Charge | Revenue or cost line, own currency and approval state | v0.5 |

## Idempotency contract (CR-14)

Every critical command uses one shared mechanism. If a request is retried after its response was lost, the client gets the original result and nothing happens twice.

| Rule | Contract |
| --- | --- |
| Applies to | Assign/reassign/release resources, status commands, document upload commit, invoice issue, credit note, factoring submission, payment application, settlement approval, settlement export, imports |
| Key | Client sends an `Idempotency-Key` header (UUID v4); required on these commands, otherwise 400 |
| Scope | Key is unique per (organization, user, operation name); the same key on a different operation is a different record |
| Fingerprint | SHA-256 of the canonical request body + path parameters, stored with the key |
| Storage | Key, fingerprint, status (in progress / completed), response code and body are written **in the same database transaction** as the business change |
| Replay, same fingerprint | Returns the stored response with the original status code and a `Idempotent-Replay: true` header; no side effects |
| Replay, different fingerprint | 422 with code `IDEMPOTENCY_KEY_REUSED`; nothing changes |
| Concurrent requests with one key | The second waits on a row lock, or gets 409 `REQUEST_IN_PROGRESS` after 5 s; never two executions |
| Failure | If the business transaction rolls back, the key isn't stored, so a retry runs normally |
| Retention | 7 days for API keys; driver offline queue items keep their key until the server confirms |
| Business-level guard | Keys are a second line: uniqueness constraints still enforce the rule itself (one invoice per billable load, one settlement per driver per period, one booking per time range) |
| Background consumers | Outbox events carry an event ID; consumers record processed IDs in the same transaction as their effect |

**Required tests per command:** lost response then retry → one effect; same key with changed body → 422; two parallel requests with one key → one effect; retry after rollback → succeeds once. Test names start with the requirement ID, e.g. `FIN03_issueRetryAfterLostResponseCreatesOneInvoice`.

## Financial rules (CR-17, CR-18, CR-19, CR-21)

Money changes only through recorded transactions. Each invoice, payment and settlement has exactly one currency. Factoring keeps gross amounts, fees and net cash apart so nothing is deducted twice.

### Currency (CR-17)

| Object | Rule |
| --- | --- |
| Load | May hold revenue and costs in different currencies; each amount carries its own currency |
| Invoice | One billing currency; every line in it uses that currency |
| Payment | One currency per payment transaction; it can only be applied to invoices in the same currency |
| Driver settlement | One currency per statement (normally CAD; to confirm, A-16) |
| Reports | Totals per currency, side by side |
| Converted figure (e.g. profit on a USD load with CAD costs) | Only with an FX rate the user enters, showing its rate, source and date; otherwise shown as "needs exchange rate" |

This replaces the "invoice or settlement holding both currencies" wording in XB-06.

### Factoring transactions (CR-18)

Every factoring event is its own immutable transaction: submitted, rejected, gross advance, fee, net cash received, reserve held, reserve adjustment, reserve released, additional fee, chargeback, chargeback repaid. One funding deposit can cover a batch of invoices and is split per invoice.

Illustrative example only. Real terms come from the carrier's factoring contract (A-11):

| Line | Amount |
| --- | --- |
| Invoice | $5,000.00 |
| Gross advance (90%) | $4,500.00 |
| Fee deducted from the advance | $100.00 |
| Net cash received | $4,400.00 |
| Reserve held (10%) | $500.00 |
| Reserve released later | $500.00 |
| Total cash received | $4,900.00 |
| Factoring cost | $100.00 |

Check rule: gross advance + reserve = invoice amount; net cash = gross advance − fees taken at funding; the fee is recorded once, as an expense. A mismatch against the factor's statement opens a reconciliation item.

### Invoice overrides (CR-19)

| Condition | Can it be overridden? |
| --- | --- |
| Optional document missing | Yes, if the customer's document rules allow it |
| POD missing | Only under an approved billing exception, by accounting manager, with a reason |
| Open critical problem on the load | Only by a manager, with a reason, if the tenant's policy allows it |
| Charge not approved | No |
| Totals don't reconcile | No |
| Invoice already issued for this load | No |
| User lacks permission | No |
| Document failed malware scan | No |
| Currency mismatch | No |

Every override is audited with who, when, why and the condition it bypassed.

### Settlement integrity (CR-21)

- The pay rule in force is copied into each pay line when calculated (a snapshot), so later rule changes don't alter past pay.
- One settlement per driver per pay period, enforced by a database constraint; a load's pay is in at most one approved settlement.
- Corrections are new lines linked to the original line, never edits.
- Mileage stores its unit (km or mi) and its source; conversions are explicit.
- Each export has an ID; the payroll provider's acceptance or rejection is recorded against it.
- Deduction types must be approved by the carrier after checking with its payroll or employment-law adviser; FleetOps enforces the approved list but doesn't decide what's lawful.

## Support coverage and fallback (CR-22)

During the pilot, the carrier's current system is the fallback for every failure, so no outage can stop its operations. Support is best effort by one person, with hours written into the pilot agreement. Nothing is promised 24/7.

| Situation | What the carrier does | What the founder does | Target response (proposed, agree in COM-06) |
| --- | --- | --- | --- |
| FleetOps unavailable | Keeps working in the current system; notes loads done there | Acknowledge, fix or roll back, then reconcile the gap (MIG-04) | Acknowledge within 2 business hours |
| Dispatch data wrong | Uses the current system's record as the truth | Fix data and root cause; add a regression test | Same business day |
| Driver can't send documents | Driver uses the existing channel (e.g. WhatsApp or email) | Investigate the queue; tell the driver | Next business day |
| Invoice or packet looks wrong | Stops billing that workflow in FleetOps; bills from the current system | Freeze the workflow, correct it, and issue credit notes only with accounting's approval | Same business day |
| Suspected security problem | Reports immediately by phone | Follow the incident plan (PRV-07): contain, assess, inform | Within 1 hour, any time |
| Founder unavailable (sick, travel, job) | Continues in the current system; the founder names a backup contact if one exists | Tell the carrier in advance about planned absences | — |

Before first real data: a one-page runbook per situation, a shared contact sheet, and one rehearsal with the carrier (for example, switch dispatch back to the old system for an hour and reconcile). A paid on-call arrangement is decided only at v1.0 (D-09).

## G0 discovery guide

Five sessions over about two weeks (roughly 25–35 hours) answer A-01 to A-21 and give D-05 its evidence. The goal is to learn how the carrier works and what costs it most, not to sell FleetOps.

### Ground rules

1. Ask the owner's permission to observe and take notes. Record audio only with each person's OK.
2. Collect only redacted samples (names, addresses, rates and phone numbers blacked out) and only with written OK (COM-04).
3. Ask about the **last real case** ("Walk me through the last load that…"), not about opinions or the future.
4. Don't describe FleetOps until session 5. Early pitching makes people agree politely.
5. Family relationship: talk to staff directly, not only the owner, and ask for numbers to check what you hear.
6. Write facts and quotes in one column, your interpretations in another.

### Sessions

| # | Who | Length | Goal | Answers |
| --- | --- | --- | --- | --- |
| 1 | Owner | 60–90 min | Current software, costs, biggest problems, pilot willingness, who decides | A-01, A-02, A-03, A-13, A-19, A-20, D-03, D-04 |
| 2 | Dispatch (shadow) | Half day | Watch real loads from booking to dispatch; time each step | A-02, A-04, A-05, A-06, A-07, A-08 |
| 3 | Accounting and factoring (shadow) | Half day | Watch delivered loads become invoices, packets and driver pay | A-09, A-11 to A-17 |
| 4 | Customer support + 2–3 drivers | 1–2 h total | Status calls, document habits, phones, language | A-06, A-09, A-10, A-18, A-21 |
| 5 | Owner + one accounting user | 60 min | Test the delivery-to-payment prototype and a hand-made packet (CR-12) | D-05 |

### Session 1: owner questions

- Which software do you use for loads, invoices and driver pay? Since when? What does it cost per month, and when does the contract end?
- If you could fix one thing in the office tomorrow, what would it be? What does it cost you now (hours, late cash, mistakes)?
- Walk me through the last time a load went wrong. What happened, and who fixed it?
- What share of loads comes from brokers, from direct shippers, and from cross-border lanes?
- Which factoring company do you use, which loads do you factor, and how long from delivery until the cash arrives?
- Have you tried other software before? Why did you stop or stay?
- Would you test new software alongside the current one? Who could give time to it, and how many hours a week?
- Who would sign an agreement, and who would be my day-to-day contact?

### Session 2: dispatch observation

For each load you watch, record: time received, how it arrived (email, phone, portal, rate con PDF), every system or tool touched, minutes of typing, phone calls made, how a driver and truck were chosen, any conflict or double-check, and the time dispatched. Also note interruptions, workarounds (sticky notes, spreadsheets, WhatsApp) and anything the dispatcher says is annoying.

### Session 3: accounting observation

For 5–10 delivered loads: date delivered, date POD received and how, missing or bad documents, minutes to build the invoice, minutes to build the factoring packet and how it's sent, date funded, and how short pays or chargebacks are handled. For driver pay: the rules, the time to run one pay period, the tools used, and common disputes.

### Session 4: support and driver questions

- Support: how many "where's my load" calls or emails per day? Where do you look to answer? How long does it take?
- Drivers: how do you send BOLs and PODs today? What goes wrong? Which phone do you use, and who pays for it? Which language do you prefer for an app?

### Baseline measurements

| Measure | How | Why |
| --- | --- | --- |
| Minutes to enter and dispatch one load | Time 5+ loads | Dispatch value |
| Days from delivery to invoice, and to factoring submission | Last 20 loads from records | Delivery-to-payment value |
| Loads per month with a missing or late document | Accounting estimate + records | Document value |
| Status calls per day | Support count for 3 days | Support value |
| Hours per pay period on settlements | Accounting | Settlement value |
| Double-bookings or dispatch mistakes per month | Dispatcher estimate | Integrity value |

### Session 5: prototype test (CR-12)

Show a clickable prototype of A1 (ready to bill) and A2 (factoring packet) using 3 of their own redacted loads. Also hand-build one factoring packet in the format their factor needs, and time it against their current process. Ask them to do 5 tasks without help: find loads ready to bill, see why one is blocked, build a packet, mark it submitted, record funding. Note completion, time, confusion and their words.

### Outputs

- A discovery report: answers to A-01 to A-21 marked confirmed, partly confirmed or unknown, with sources.
- The top three problems ranked by monthly cost (hours × staff cost, or days of cash delay).
- **D-05 recommendation:** which workflow to build first (dispatch, delivery-to-payment, or support), with the evidence.
- Collected samples listed in `docs/discovery/` (redacted only).

## Architecture decision register

There are 16 decisions: 12 proposed for approval now and 4 that wait for evidence or a vendor choice. Each one becomes a short file in `docs/adr/` (context, decision, options rejected, consequences).

| ADR | Decision | Status | Why / what it waits for |
| --- | --- | --- | --- |
| ADR-001 | One modular monolith: Spring Boot API + Next.js web app; modules platform, dispatch, execution, documents, billing, settlements, support; no microservices, Kafka, Kubernetes or Redis until measured need | Proposed | One engineer; easiest to test and run |
| ADR-002 | Java 21, Spring Boot 3.x, Maven; Next.js + TypeScript + Tailwind + accessible primitives + TanStack Table | Proposed | Baseline from SRS; latest supported versions checked at FND-03 |
| ADR-003 | PostgreSQL 16+ with Flyway; UUID primary keys; tenant-scoped business numbers; `NUMERIC(19,4)` money + currency code; `timestamptz` UTC + IANA facility zone; optimistic locking via version columns | Proposed | Integrity in the database, not only in code |
| ADR-004 | Tenant isolation (CR-13): three database roles: `fleetops_owner` (owns schema, used only by migrations), `fleetops_app` (runtime, no ownership, no BYPASSRLS), `fleetops_readonly` (reports); `ENABLE` + `FORCE ROW LEVEL SECURITY` on every tenant table; policies use `current_setting('app.org_id', true)` and deny when unset; tenant set with `SET LOCAL` inside each transaction; composite foreign keys with `organization_id` | Proposed | Database stops leaks even if code has a bug |
| ADR-005 | Identity: a managed identity service (OIDC) for sign-in, MFA, password reset and lockout; the app keeps memberships and roles | Accepted: Auth0 (F-03, 4 Dec 2026) | Avoids building account security ourselves; needs price and Canadian data handling checked |
| ADR-006 | Hosting: managed containers + managed PostgreSQL with point-in-time recovery + S3-compatible storage, Canadian region preferred | Pending vendor (F-04) | Budget $37–150 CAD/month pre-pilot is a planning allowance, not a quote |
| ADR-007 | Idempotency contract as in the idempotency section, implemented once as shared infrastructure | Proposed | CR-14 |
| ADR-008 | Separate state machines per object, each with an explicit transition table in code and tests (see diagram) | Proposed | CR-15 |
| ADR-009 | Freight order and load are separate entities; 1 order → 1 load enforced until A-04 shows splits or consolidation are needed | Proposed | CR-16 |
| ADR-010 | Driver app as a PWA with an IndexedDB queue; at-least-once sending + idempotent processing; foreground sync with a visible queue | Moved later by CR-25 (Samsara Driver App first); experiment F-05 when it comes back | CR-20: test on Android and iPhone; fallback is a thin native wrapper (e.g. Capacitor) |
| ADR-011 | Transactional outbox + in-app workers; at-least-once; consumers idempotent by event ID; order guaranteed per aggregate only; versioned payloads | Proposed | Simple and reliable without a broker |
| ADR-012 | Malware scanning with ClamAV in a separate worker container | Pending cost check | Running cost and memory need measuring; a managed scanning service is the alternative |
| ADR-013 | API style: REST + OpenAPI generated from code; problem-details error format with a correlation ID; 404 for other tenants' records | Proposed | Predictable contracts for tests |
| ADR-014 | Web app talks to the API through a server-side layer (Next.js route handlers); tokens kept in httpOnly cookies, never in browser storage | Proposed | Same pattern proven in FinTrust |
| ADR-015 | Testing: JUnit 5, Mockito, Testcontainers PostgreSQL, REST Assured, Playwright, k6; test names start with requirement IDs | Proposed | Traceability (CR-23) |
| ADR-016 | One coding agent per branch; every change through a pull request with CI and the founder's review; no agent approves its own release | Proposed | Control over AI-written code |

## Private repository structure

The whole product lives in one private GitHub repository. The API and web app sit side by side, and the docs live next to the code they describe. Anything shown publicly later goes in a separate portfolio repository with synthetic data only.

```text
fleetops/
├── apps/
│   └── web/                     # Next.js + TypeScript (office workspaces + driver PWA)
├── services/
│   └── api/                     # Spring Boot modular monolith (Maven)
│       ├── src/main/java/.../platform/     # orgs, memberships, auth, audit
│       ├── src/main/java/.../shared/       # idempotency, outbox, money, time
│       ├── src/main/resources/db/migration/ # Flyway
│       └── src/test/java/                  # unit, Testcontainers, REST Assured
├── quality/
│   ├── e2e/                     # Playwright
│   ├── performance/             # k6
│   └── data-generator/          # synthetic tenants, loads, drivers
├── infrastructure/
│   └── local/                   # compose.yaml: PostgreSQL, MinIO, ClamAV, Mailpit
├── docs/
│   ├── requirements/            # SRS export, change-request register, traceability.csv
│   ├── adr/                     # ADR-001 …
│   ├── discovery/               # notes, redacted samples, discovery report
│   └── runbooks/                # incidents, fallback, restore drill, release
├── .github/
│   ├── workflows/               # ci.yml, security.yml
│   ├── pull_request_template.md # requirement IDs + test evidence
│   └── CODEOWNERS
├── AGENTS.md                    # rules for every AI tool (shared)
├── CLAUDE.md                    # points to AGENTS.md + Claude-specific notes
├── SECURITY.md
├── CONTRIBUTING.md
└── README.md
```

**Repository rules:** the main branch is protected; every change goes through a pull request that lists requirement IDs and links its test evidence; CI must pass; secrets live only in the host's secret store; no real customer data in the repository, issues or AI prompts.

## v0.1 engineering issues

v0.1 splits into 22 issues of 2–16 hours each, about 115–185 hours in total (rough estimates, to be re-planned after FND-06). None starts before G0 passes. Issues over 8 hours get split into smaller GitHub issues when started.

| ID | Issue | Requirements | Depends on | Acceptance test | Hours |
| --- | --- | --- | --- | --- | --- |
| FND-01 | Private repo, branch protection, PR template, CODEOWNERS, AGENTS.md and CLAUDE.md | SEC-09, ADR-016 | G0 | A PR with failing CI can't merge | 2–3 |
| FND-02 | `traceability.csv` and a CI check | CR-23 | FND-01 | CI fails when a v0.1 requirement has no issue or test ID | 3–4 |
| FND-03 | Spring Boot skeleton, Maven, health endpoint, Testcontainers base test | ADR-001, ADR-002 | FND-01 | `mvn verify` runs a PostgreSQL Testcontainers test green in CI | 3–5 |
| FND-04 | Next.js skeleton with server-side API layer and httpOnly session cookie | ADR-014, UX-09 | FND-01 | Playwright smoke test passes; no token in browser storage | 4–6 |
| FND-05 | Local environment: compose file with PostgreSQL, MinIO, Mailpit | ADR-006 | FND-03 | One command starts everything on a clean Mac, following the README | 2–3 |
| FND-06 | CI security: dependency, secret and static scans | SEC-09 | FND-01 | A committed fake secret fails CI | 3–4 |
| FND-07 | Database roles; Flyway runs as owner, app runs as `fleetops_app` | CR-13, ADR-004 | FND-03 | Tests: app role can't ALTER, DROP or bypass RLS, and owns no table | 3–5 |
| FND-08 | Organizations and memberships; composite FKs; RLS enabled and forced, deny when unset | PLT-01, PLT-02, SEC-02, SEC-03 | FND-07 | No tenant set → 0 rows; cross-tenant FK insert fails | 6–8 |
| FND-09 | Tenant context per transaction (`SET LOCAL`) from the signed-in membership | SEC-01, SEC-02, CR-13 | FND-08 | 1,000 interleaved requests from 2 tenants over a 2-connection pool: no leak | 6–10 |
| FND-10 | Cross-tenant test framework covering every endpoint and role | SEC-06 | FND-09 | A new endpoint without a cross-tenant test fails the build | 6–10 |
| FND-11 | Idempotency infrastructure | CR-14, ADR-007 | FND-08 | The four required tests pass on a sample command | 6–10 |
| FND-12 | Managed identity sign-in; MFA for privileged roles; session end on removal | PLT-03, SEC-13 | F-03, FND-04, FND-09 | Removed member locked out ≤ 15 min; owner can't skip MFA | 8–16 |
| FND-13 | Invitations, last-owner rule, revalidation on organization switch | PLT-04, CR-13 | FND-12 | Reused or expired invite fails; last owner can't be removed; switching re-checks membership | 6–10 |
| FND-14 | Tenant lifecycle: active, suspended, closed | PLT-05 | FND-09 | A suspended tenant's write gets a clear error; its jobs skip and log | 4–6 |
| FND-15 | Role permission matrix, deny by default | SEC-07 | FND-12 | A test per endpoint per role | 6–10 |
| FND-16 | Append-only audit log (insert-only grant) | SEC-08 | FND-07 | App role can't UPDATE or DELETE audit rows; no secrets logged | 4–6 |
| FND-17 | Sign-in rate limits and lockout (where the identity service doesn't cover them), security headers, CSP, reserved slugs | SEC-10, SEC-13, SEC-14 | FND-12 | 10,000-attempt test gets no session; header scan passes; "admin" slug rejected | 6–10 |
| FND-18 | Design tokens, app shell, accessibility checks | UX-02 to UX-09 | FND-04 | axe checks pass; whole shell usable by keyboard | 8–12 |
| FND-19 | Org admin screens: settings, invitations, roles, audit viewer (M2) | PLT-02 to PLT-04, SEC-08, UX-05 | FND-15, FND-18 | Playwright: invite → accept → role change appears in audit | 8–12 |
| FND-20 | Synthetic data generator | REL-03 | FND-08 | Same seed → same 2 tenants with 30 trucks each | 4–6 |
| FND-21 | Staging deployment, point-in-time backups, monitoring, alerts | REL-06, REL-11, MIG-09 | F-04, FND-03 | A simulated failure alerts within 5 min; backups listed | 6–10 |
| FND-22 | Restore drill and v0.1 release verification | REL-07, REL-08, SEC-06 | all above | Restore to a separate environment matches counts; release checklist signed | 6–10 |

## Decisions that need founder approval

Eleven decisions are yours. F-01, F-05, F-06, F-08 and F-11 are needed now to start G0 well. F-02, F-03, F-04 and F-07 block v0.1.

| ID | Decision | Options | Recommendation | Blocks |
| --- | --- | --- | --- | --- |
| F-01 | Approve this pack: freeze SRS v2.4, accept CR-12 to CR-23 | Approve / change | Approve | G0 |
| F-02 | When coding starts (D-16) | January 2027 alongside NPower / after 26 Mar 2027 | After G0 passes, and not before your NPower schedule allows 15+ steady hours a week | v0.1 |
| F-03 | Identity service vendor | Managed OIDC service / Spring Security built in-house | **Decided 4 Dec 2026: Auth0** (OIDC, Authorization Code + PKCE; PostgreSQL stays the source of tenancy and roles). ADR-0005; plan in `docs/engineering/identity-plan.md` | v0.1 |
| F-04 | Hosting provider and region | Compare 2–3 managed hosts | Canadian region, point-in-time recovery, within the budget cap | v0.1 |
| F-05 | Allow a throwaway offline PWA experiment during G0 (no customer data, not product code) | Yes / no | Yes: it de-risks CR-20 cheaply | G0 |
| F-06 | Weekly hours and money cap for the next 6 months (hosting, identity, legal, insurance, AI tools) | Set a number | Write both down; review monthly | G0 |
| F-07 | First workflow to build (D-05) | Dispatch / delivery-to-payment / support | Decide from discovery evidence only | v0.1 scope |
| F-08 | Agreement terms: IP, pilot price (D-03), who signs (D-04), lawyer (D-08) | — | One-page agreement reviewed by a lawyer before any real data | G0 |
| F-09 | Product name (D-01) | — | Choose before any branding or domain spend | Branding |
| F-10 | AI tool roles (ADR-016): Claude Code implements, Gemini researches UX, Kimi reviews money and security, you approve | Approve / change | Approve | v0.1 |
| F-11 | Also interview 2–3 other carriers during G0 | Yes / later | Yes: one carrier is a sample of one, and these talks cost only time | G0 |

Next step: approve F-01, F-05, F-06, F-08 and F-11, then book session 1 with the owner.
