# ADR-0019: Driver and truck assignment for WF-02

- **Status:** Accepted, 6 Dec 2026 (founder approved the scope and the choices on #87)
- **Deciders:** Founder (approver); Claude (author)
- **Requirements:** DSP-03 (minimal), DSP-04, K-08, CR-14, CR-15, UX-06. Issue WF-02 (#87).

## Context

Workflow 2 answers one question: **who and what is assigned to this load, and are they free for the
planned window?** A dispatcher picks a driver, a truck and a window for a planned load. FleetOps must refuse
overlapping bookings, also when two saves arrive together, while allowing back-to-back windows. A truck that
is out of service in the window can't be taken. SRS K-08 decided this belongs to the database: half-open
ranges, and one constraint for bookings and out-of-service windows.

## Decision

### 1. Records

| Record | Purpose |
| --- | --- |
| `driver` | Display name, status (active or inactive). Seed script only in WF-02 |
| `truck` | Unit number (unique per organization), status. Seed script only in WF-02 |
| `load_assignment` | The **assignment lifecycle** (CR-15): one load, one driver, one truck, a window, a status. At most one `reserved` assignment per load |
| `resource_booking` | When a resource is taken: one row per resource of an assignment, plus a truck's out-of-service windows |

- Every table follows the platform rules:
  - forced RLS and composite tenant keys;
  - the read-only trigger;
  - no DELETE for the API role.
- **The API role can't insert or update drivers and trucks yet.** Fleet screens are a later slice.
- **`assignment.created` is audited**, with IDs only.

### 2. One exclusion constraint (K-08)

`resource_booking` has `EXCLUDE USING gist (organization_id WITH =, resource_type WITH =, resource_id WITH =,
window_range WITH &&) WHERE (status = 'active')`.

- **Half-open windows:** `[start, end)` `tstzrange`, so 10:00–12:00 and 12:00–14:00 touch without overlapping. A CHECK keeps every window bounded, non-empty and at most 14 days long.
- **Races:** when two transactions book the same resource, PostgreSQL makes the second wait and then refuses it (SQLSTATE 23P01).
  - The API rolls that save back.
  - It then reads what won, and answers **409 `resource-unavailable`** with a plain-English reason (which load or out-of-service window, and when).
  - A normal overlap is found by a check before the insert, and gets the same answer.
- **Real foreign keys, not a free-form id.** The blueprint suggested a free-form `resource_id`. Instead, each row has a `driver_id` or a `truck_id` with a composite foreign key. `resource_type` and `resource_id` are **generated** from them, so the constraint can't be fooled by an id from another organization. This keeps the SEC-03 rule that every foreign key between tenant tables includes the organization.
- **`btree_gist` is created by the administrator's bootstrap script** (`db/bootstrap/roles.sql`, run by `make up`, CI and the tests), because the migration role may not create extensions. The migration stops with a clear message if it's missing.

### 3. Lifecycles stay separate (CR-15, CR-29)

- The load stays **planned**. The assignment starts **`reserved`**, which the board shows as "Assigned".
- Dispatching (to `active`), releasing and reassigning (DSP-06) are later named commands, each with its own transition and migration.

### 4. Time zone per organization (UX-06)

- `organization.time_zone`, default `America/Edmonton`.
- Dispatchers enter local times in it, and the API converts them with `java.time`:
  - a time skipped by the spring clock change is refused (`time-skipped`);
  - a repeated fall-back time uses its first occurrence.
- **Shown times (amended 7 Dec 2026, #89).** Java converts the entered time, and Java also produces what is shown: the local times, their **explicit UTC offset**, and the text, for example "Dec 16, 10:00–14:00 (UTC-06:00)". The website prints that text and never converts time zones itself. Abbreviations (MST, MDT, ABT) are not used, because runtimes disagree about them.
- **Alberta Time (ABT)** is UTC-06:00 all year since November 2026. Java, PostgreSQL and Node each carry their own copy of the time-zone rules, and the founder's Mac showed "MST" for December 2026 before this change. Three guards:
  - `UX06_albertaTimeIsUtcMinusSixAllYearAfterTheChange` fails on a JDK whose rules predate the change;
  - `UX06_javaAndPostgresqlAgreeOnTheOrganizationTimeZones` fails if Java and PostgreSQL disagree;
  - the end-to-end test checks that an Edmonton window entered as 10:00–14:00 shows as "10:00–14:00 (UTC-06:00)".

### 5. API and permission

| Endpoint | Permission |
| --- | --- |
| `GET /api/v1/resources/availability?start&end` | `loads.view` |
| `POST /api/v1/loads/{id}/assignment` (idempotent, CR-14) | `loads.assign`: owner, admin, dispatcher |

## Options considered

| Option | Why not chosen |
| --- | --- |
| Check overlaps in the application only (`SELECT … FOR UPDATE`) | Easy to miss a path; K-08 requires the database to decide |
| Separate constraints for assignments and out-of-service | K-08: one constraint, so the two can't disagree |
| Free-form `resource_type` and `resource_id` without foreign keys | Loses tenant-safe referential integrity (SEC-03) |
| A booking column on the load | Mixes the assignment lifecycle into the load (CR-15) |

## Consequences

- **Later slices extend this model:** reassignment, release, dispatch, trailers and driver time-off become new booking types or statuses under the same constraint.
- **Drivers and trucks are seeded for the demo** (`scripts/seed-synthetic-fleet.sh`, local and CI only). Fleet screens need their own issue.
- **Running it after `git pull`** needs `make up` once (for `btree_gist`), then `make api`.
- **Amendment (#89, 7 Dec 2026):** the database also enforces that a reserved assignment has exactly one active driver booking and one active truck booking with its own resource and window (`V202612071000`):
  - composite foreign keys including the window;
  - a unique index per resource kind;
  - a check at commit (`FO422`).
