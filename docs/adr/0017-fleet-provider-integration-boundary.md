# ADR-0017: Fleet and ELD provider integration boundary

- **Status:** Proposed. **Implementation is blocked** until Samsara API access is verified (INT-01, #51)
  and this contract is approved (INT-02, #52)
- **Date:** 2026-12-04
- **Deciders:** Founder (approver); Claude (author)
- **Requirements:** CR-24 (approved with conditions), CR-25, CR-26; founder's architecture requirements of 4 Dec 2026

## Context

The design partner runs Samsara for ELD, GPS and its driver app. Other carriers use Motive, Geotab,
other providers, or no telematics at all. FleetOps is an independent product: it must work with any of
them and with none, and must not become an extension of one vendor's product.

## Decision (proposed)

**1. One boundary, inside one module.** A new `integrations` module (same `api/`, `application/`,
`domain/`, `infrastructure/` layout) owns everything provider-specific. Core modules (`dispatch`,
`execution`, `documents`, `billing`, `settlements`) talk only to a small FleetOps-owned port, for example:

| Port operation (FleetOps words) | Samsara adapter does |
| --- | --- |
| Send a load assignment to a driver | Create or update a Samsara route |
| Cancel or change a load assignment | Patch or delete the route |
| Receive a stop event (arrived, departed) | Webhook `RouteStopArrival` / `RouteStopDeparture` |
| Receive a driver document (BOL, POD) | Form submission webhook + document download |
| Read latest position, hours available | Location and HOS endpoints |

No Samsara class, field name or ID type appears outside `integrations`. A second provider is a second
adapter behind the same port.

**2. FleetOps is the system of record** for customers, orders, loads, rates, invoices, settlements and
documents once received. Providers are the system of record for what they measure: GPS, engine data,
hours of service. FleetOps keeps copies it needs (an arrival time, a POD file) as its own records.

**3. Identifier mapping.** One table, `external_reference` (`organization_id`, `provider`,
`entity_type`, `fleetops_id`, `external_id`, `last_synced_at`), unique per tenant, provider and
external ID. Where the provider allows it, we also store our ID on their object (Samsara's guide
recommends both).

**4. Tenant credentials.** Each tenant connects its own provider account (OAuth for Samsara). Tokens
are stored encrypted, per tenant, never logged, revocable by the tenant, and never shared across tenants.

**5. Failure is normal.** Outgoing calls go through the transactional outbox (ADR-011) with retries,
backoff and respect for rate limits. Incoming events are idempotent (CR-14): duplicate or out-of-order
webhooks change nothing twice. A sync status per load shows *sent*, *failed*, or *out of date*, with
a retry button.

**6. Ownership and sync rules.** Each synced field has one owner and one direction, written in a table
in this ADR when INT-02 approves it (example: load stops: FleetOps → provider; arrival time: provider →
FleetOps; a dispatcher edit always wins over an older provider value).

**7. Works without the provider.** If Samsara is down, or a carrier has no provider, every core workflow
still runs manually: dispatch by phone or message, POD uploaded by the office, arrival times typed in.
The integration only saves typing; it never blocks a load, an invoice or a settlement.

**8. Future providers** add an adapter and a mapping, not changes to core modules.

**9. Not a framework.** We build the port for the operations above, one adapter (Samsara) and the
mapping table, nothing generic beyond what the second provider will prove we need.

**10. Verify before building.** INT-01 checks partner-program terms and cost, sandbox access, which
customer plans allow API apps, OAuth scopes, endpoints, rate limits, webhook setup and data terms.
Until then, nothing in this ADR is implemented.

## Options rejected

- **Samsara data model in the core** (store routes, Samsara IDs on loads): fastest first version,
  but locks the product to one vendor and makes the second provider a rewrite.
- **Integration platform or iPaaS now:** cost and complexity before we have even one live connection.

## Consequences

- A little more code up front (the port and the mapping table).
- The manual workflow is a real feature with tests, not a fallback added later.
- Each provider's terms and data rules are reviewed before its adapter is built.
