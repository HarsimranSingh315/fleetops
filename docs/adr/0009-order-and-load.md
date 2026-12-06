# ADR-0009: Freight order and load, and the first slice of each

- **Status:** Proposed. The founder approves it, after the design partner's answers (`docs/discovery/first-workflow-validation.md`), before any business schema is committed (planning pack: v0.2 gate).
- **Date:** 2026-12-06
- **Deciders:** Founder (approver); Claude (author)
- **Requirements:** CR-15 (separate state machines), CR-16 (order and load are separate; 1 order = 1 load), CR-17 (one currency per money object), CR-14 (idempotency), DSP-01, DSP-02, DSP-07, DSP-08. Issue WF-01 (#81).

## Context

The first demo (WF-01, #81), on the founder's Mac with synthetic data only (CR-26):
1. a dispatcher enters a freight order;
2. that creates its linked load;
3. the dispatcher finds the load on a dispatch board, with its pickup and delivery stops.

The planning pack already decided two principles:
- **An order is the customer's request** (who, what, when, the price), and **a load is the operational movement** (stops, assignment, events). Charges attach to the order and events to the load, and early releases enforce exactly one load per order (CR-16).
- **Each object has its own state machine**, changed only through named commands with a transition table, instead of one giant status (CR-15).

This ADR fixes what those mean for the **first slice**, so the first business tables are small, right and easy to extend.

Most of it comes from the requirements. A few choices are judgement calls; they are marked **(choice)** and listed again in section 6.

## Decision

### 1. Entities in the first slice

All tables follow the platform rules:
- `organization_id`, forced row-level security, composite foreign keys that include the organization;
- the read-only trigger for suspended organizations;
- `version` for optimistic locking, and UTC `timestamptz`.

| Entity | Fields in the first slice | Later |
| --- | --- | --- |
| **Customer** (DSP-01, minimal) | Name, status (active or inactive), default currency (CAD or USD) | Billing details, terms, factored or direct, tax number, document rules, brokers (A-03) |
| **Freight order** | Order number (per organization, for example `O-1001`), customer, customer reference, **agreed rate as `NUMERIC(19,4)` plus currency (CAD or USD)**, equipment type, commodity, weight with its unit (lb or kg) **(choice)**, notes | Charges (v0.5), cross-border fields (wait for XB-01) |
| **Load** | Load number (`L-1001`, the same digits as its order while it's 1:1) **(choice)**, its order (**unique**, so 1 order = 1 load), status | Assignment (DSP-03, DSP-04), events (v0.3) |
| **Stop** | Load, sequence (1, 2, …, unique per load), kind (pickup or delivery), facility name, address lines, city, province or state, country (CA or US), **facility time zone (IANA, for example `America/Edmonton`)**, appointment window start and end (stored in UTC, shown in the facility's zone), reference, notes | Border stops (XB-01), stop events (v0.3) |

**Stop rules in the first slice:**
- at least one pickup and one delivery;
- the first stop is a pickup and the last is a delivery;
- the window end is not before its start;
- a window can't start before the previous stop's window start.

Multi-stop loads already fit the model. How common they are, and whether partials or team drivers matter, is A-04.

**Equipment types in the first slice** **(choice):** dry van, reefer, flatbed, step deck, other. This is a fixed list until A-05 (the carrier's asset list); later a per-organization list.

### 2. State machines (CR-15)

**Freight order:** `open → completed` or `open → cancelled` (with a reason).
- The first slice only creates **open** orders.
- **Completed** later follows the order's money (v0.5), not the truck's movement.

**Load (the shipment machine):** `booked → dispatched → in transit → delivered → completed`, or `cancelled` with a reason.
- The first slice only creates **booked** loads.
- Every later change is a named command with a transition table, recorded with who, when and why, and idempotent.

**Where the SRS and CR-15 differ:**
- **SRS DSP-05** lists one combined status (booked → assigned → dispatched → at pickup → loaded → at delivery → delivered → completed).
- **CR-15**, approved later, separates the machines, and it is followed here:
  - "assigned" belongs to the **assignment** machine (unassigned → reserved → active → released, with DSP-03 and DSP-04);
  - "at pickup", "loaded" and "at delivery" are **stop events** (v0.3), not load statuses.
- The board can still show "Assigned" or "At pickup" by combining these.
- This is recorded in the CR register if the founder agrees.

### 3. Booking is one command

`bookOrder` creates the order, its single load and its stops **in one transaction**:
- It is **idempotent** (CR-14, `IdempotentCommands`, operation `order.book`), so a double click books once.
- It is **audited** (new audit actions `order.booked`, with IDs only).
- Its permission is checked inside the transaction.

Creating a customer in the first slice is a plain form (also idempotent and audited).

### 4. Permissions (added to the ID-4 matrix)

| Permission | Roles **(choice)** |
| --- | --- |
| `orders.book`: create customers and book orders | owner, admin, manager, dispatcher |
| `loads.view`: see orders, loads and the board | owner, admin, manager, dispatcher, support, accounting |

Drivers see nothing here yet; their own loads come with the driver features. Every new endpoint goes into the cross-tenant catalogue (another organization gets 404) and the permission matrix.

### 5. The board and search in the first slice

- **Board:** one list of loads, newest first, with:
  - order and load number, customer, customer reference;
  - the first pickup and the last delivery: city and window **in the facility's time zone, with the zone shown** (UX-06);
  - equipment, and the rate with its currency;
  - the status **as text plus colour**.
- **Filter** by status. **Search** by order or load number, customer reference, or customer name.
- **Later:** DSP-07's full board (unassigned, planned, in transit, delivered-not-billed, problems), saved views, and 30-second freshness.

## 6. Choices for the founder (and the design partner)

1. **Weight:** entered and stored with its unit (lb or kg) as typed, or always in one unit?
2. **Numbers:** `O-1001` and `L-1001` per organization, or the carrier's own format (for example the current TMS's numbering, A-01)?
3. **Equipment list** for the first slice: dry van, reefer, flatbed, step deck, other?
4. **Who may book:** owner, admin, manager and dispatcher? (Support and accounting view only.)
5. **Record the SRS DSP-05 vs CR-15 difference** as a change request: separate machines win, and "assigned" and "at pickup" become views?

## Options considered

| Option | Pros | Cons | Why not chosen |
| --- | --- | --- | --- |
| Load only (no separate order) | Fewer tables now | Charges and the customer request mix with operations; splitting later is a migration of live data | CR-16 already decided separate entities |
| Order and load in one table with a "kind" column | One table | Two lifecycles in one row; the 1:1 rule can't be relaxed cleanly later | Same reason |
| One combined status (SRS DSP-05 list) | Matches today's TMS screens | Mixes the assignment and stop-event lifecycles; harder to keep invariants | CR-15 |
| **Separate order, load and stops, 1:1 enforced by a unique key** | Matches CR-16; relaxing 1:1 later is dropping one constraint plus an ADR | Two numbers to show (order and load) | **Chosen** |

## Consequences

- **The first business migration** adds customer, freight order, load and stop. Each table gets RLS, composite keys and the read-only trigger, and the existing meta-tests cover them automatically.
- **New permissions** extend the permission matrix document and its generated tests.
- **Time-zone tests are required:** daylight-saving tests for stop windows (DSP-02), including a window in the skipped hour (spring forward) and in the repeated hour (fall back).
- **No real carrier data:** synthetic records only, until the COM-01 to COM-04 agreement.
- **Revisit when:**
  - A-04 shows splits or consolidation (a new ADR relaxes 1:1);
  - A-05 gives the equipment list;
  - XB-01 approves the cross-border fields.
