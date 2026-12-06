# ADR-0009: Freight order, load and stops for the first demo slice

- **Status:** Proposed. The founder approves it after the partner check and after revising it with the partner's answer. Approval comes before any business schema is committed.
- **Date:** 2026-12-06
- **Deciders:** Founder (approver); Claude (author)
- **Requirements:** CR-15 (separate lifecycles), CR-16 (order and load are separate; 1 order = 1 load), CR-14 (idempotency), DSP-02 and DSP-07 (small parts of each). Issue WF-01 (#81). SRS clarification: CR-29 (Proposed).

## Context

**Milestone 1** (founder, WF-01): a dispatcher in organization A signs in locally, creates one synthetic freight order, creates its linked load with pickup and delivery stops, and sees that load on a board. A user in organization B, using the same screens, cannot see A's order or load.

The planning pack already decided two things:
- **Order and load are separate.** An order is the customer's request and a load is the movement. Exactly one load per order in early releases (CR-16).
- **Each record has its own lifecycle.** Changes happen only through named commands checked against a transition table (CR-15).

This note fixes the **smallest** model that meets Milestone 1. A field is added only if the design partner needs it to judge the workflow.

## Decision

### 1. Records

| Record | Fields |
| --- | --- |
| **Order** | ID, organization, reference (text, unique per organization), status |
| **Load** | ID, organization, order ID (**unique**, so one load per order), status |
| **Stop** | ID, organization, load ID, type (pickup or delivery), sequence (1, 2, …; unique per load), location label (short text, for example "Calgary yard") |

All three also have the usual columns: created and updated times in UTC, who created it, and `version`.

**How a stop stays in the same tenant as its load:**
- every table has `organization_id`, with row-level security enabled and forced;
- the load points to its order with the composite key `(organization_id, order_id) → order (organization_id, id)`;
- the stop points to its load with `(organization_id, load_id) → load (organization_id, id)`.

So the database refuses a stop whose organization differs from its load's, and a load whose organization differs from its order's, even if application code is wrong. The existing meta-tests check RLS and the read-only trigger on every new tenant table.

**Stop rules:** at least one pickup and one delivery; the first stop is a pickup and the last is a delivery; sequences run 1, 2, 3 without gaps.

### 2. Lifecycles (CR-15)

- **One initial state for each record in this slice.** No transitions are built yet.
- Later changes are named commands with a transition table, recorded with who, when and why, and idempotent.
- The order's lifecycle and the load's lifecycle are separate. The SRS DSP-05 single status list is clarified by CR-29 (Proposed): truck and driver assignment, and stop events, become their own lifecycles.

**State names to choose** (section 5): the order's initial state (founder candidates: *draft* or *confirmed*) and the load's (founder candidate: *planned*; the planning pack's shipment table starts at *Booked*).

### 3. Commands

**Recommended: one command**, `createOrderWithLoad`. It creates the order, its load and its stops in one transaction, so there is never an order without its load.
- Idempotent through `IdempotentCommands` (CR-14), so a double click creates one order.
- Audited as `order.created`, with IDs only (no free text).
- Permission checked inside the transaction.

The alternative is two commands (create the order, then create its load). It matches the milestone's wording more closely, but it allows an order with no load in between, and it needs a second idempotent command. Section 5 asks you to choose.

### 4. Permissions, board and isolation

- **Permissions:** the dispatcher creates and views, for the acceptance test. Which other roles may create or view is decided before the permission matrix is approved.
- **Board:** a list of loads, newest first. Each row shows the order reference, the load status, and the stops in sequence (type and location label). No filters, search, sorting, maps, calendars or drag-and-drop.
- **Isolation:**
  - an automated test that a user in organization B can't list, open or change A's records (404);
  - every new API route added to the cross-tenant catalogue;
  - a manual two-organization check on the Mac as the demo minimum.

## 5. Open choices (decide after the partner check)

1. **Order's initial state:** *draft* or *confirmed*?
2. **Load's initial state:** *planned* or *booked*?
3. **One command or two** for creating the order and its load?
4. **Which roles besides the dispatcher** may create and view?
5. **The partner's one field,** if any: add it here, and to #81, before approval.

## Later candidates (not in this slice)

Added only when the partner or a later workflow needs them, each through an issue:
- customers (DSP-01);
- rates with currency (CR-17);
- equipment type, commodity and weight;
- detailed addresses, appointment windows and facility time zones (DSP-02);
- a separate load number for people;
- board filters and search (DSP-07, DSP-08);
- assignment (DSP-03, DSP-04).

Also outside the demo: documents, GPS, invoicing, multi-leg loads, an edit-history screen, Samsara and AI extraction.

## Options considered

| Option | Why not chosen |
| --- | --- |
| Load only, no order | CR-16 decided separate records; splitting later would mean migrating live data |
| Order and load in one table | Two lifecycles in one row; one-per-order can't be relaxed cleanly later |
| One combined status list (SRS DSP-05) | Mixes assignment and stop events into the load; CR-15 separates them (CR-29) |
| **Separate order, load and stops; one load per order through a unique key** | **Chosen.** Relaxing one-per-order later means dropping one constraint, plus a new ADR |

## Consequences

- **The first business migration is small:** three tables, each with RLS, composite keys and the read-only trigger.
- **New fields need a reason:** each later field arrives with its own issue and migration, and never by editing a merged one.
- **The permission matrix and its generated tests** gain the new permission(s) when this note is approved.
- **Synthetic records only** until the COM-01 to COM-04 written authorization.
