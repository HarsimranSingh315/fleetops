# ADR-0009: Freight order, load and stops for the first demo slice

- **Status:** Proposed. The founder settled the open choices on 6 Dec 2026 (section 5). Approval waits for the partner's answer (and their one field, if any), and it comes before any business schema is committed.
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

**Initial states (founder, 6 Dec 2026):**
- **Order: `confirmed`.** Saving the order creates its load at once. A *draft* state can come later if dispatchers need to save incomplete orders.
- **Load: `planned`.** The load has its pickup and delivery stops; assignment and dispatch come later. (The planning pack's shipment table starts at *Booked*; CR-29 records that the first slice starts at *planned*.)

### 3. Commands

**One atomic command (founder, 6 Dec 2026):** `createOrderWithLoad`. It creates the order, its single load and its pickup and delivery stops in one transaction, so there is never an order without its load.
- Idempotent through `IdempotentCommands` (CR-14): a retry with the same key returns the original result, so a double click creates one order.
- Audited as `order.created`, with IDs only (no free text).
- Permission checked inside the transaction.

Two commands (create the order, then its load) were considered and not chosen: they allow an order with no load in between, and need a second idempotent command.

### 4. Permissions, board and isolation

- **Permissions (founder, 6 Dec 2026):**

  | Permission | owner | admin | manager | dispatcher | support | accounting | driver |
  |---|---|---|---|---|---|---|---|
  | `orders.create`: create an order with its load and stops | ✓ | ✓ | | ✓ | | | |
  | `loads.view`: see orders, loads and the board | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | |

  Creation stays narrow, and the office can see the board. Drivers see nothing here yet. These grants are in the "Proposed" table of the permission matrix; they move into its main table (and `RolePermissions`) in the pull request that adds the endpoints.
- **Board:** a list of loads, newest first. Each row shows the order reference, the load status, and the stops in sequence (type and location label). No filters, search, sorting, maps, calendars or drag-and-drop.
- **Isolation:**
  - an automated test that a user in organization B can't list, open or change A's records (404);
  - every new API route added to the cross-tenant catalogue;
  - a manual two-organization check on the Mac as the demo minimum.

## 5. Choices (founder, 6 Dec 2026)

| Decision | Choice | Why |
| --- | --- | --- |
| Order's first state | `confirmed` | Saving the order creates its load at once. *Draft* later if dispatchers need to save incomplete orders |
| Load's first state | `planned` | The load has its stops; assignment and dispatch come later |
| One command or two | One atomic command | Order, its single load and both stops in one transaction; a retry with the same idempotency key returns the original result |
| Roles besides the dispatcher | Owner and admin create and view; manager, support and accounting view only | Office visibility, narrow creation rights |
| The partner's one field | **Pending the partner's answer** | If they confirm the workflow and can evaluate it with these fields, add nothing |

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
