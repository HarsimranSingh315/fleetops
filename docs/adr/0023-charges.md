# ADR-0023: Charge lines: proposing, approving and keeping money exact

- **Status:** **Proposed**, 12 Dec 2026, for founder review (#117). The charge types and the approval model need
  **carrier validation**. No code.
- **Requirements:** FIN-01, FIN-02, FIN-04, DSP-12, CR-14, CR-17, SEC-07, SEC-08. Builds on WF-04 A1 and A2.

## Context

Readiness reports `CHARGES_NOT_ENTERED` for every load, because FleetOps holds no money yet. FIN-01 asks
for charges per load, each with a type, an amount, a currency, a taxable flag and a status. Only approved
charges are billed. FIN-04 asks that proposed charges are approved by accounting, with the approval logged.

## Decision (proposed)

### 1. Four separate actions, four separate permissions

| Action | Permission | Proposed roles |
| --- | --- | --- |
| Propose a charge (or change a proposed one) | `charges.propose` | owner, admin, dispatcher, accounting |
| Approve or reject a charge | `charges.approve` | owner, accounting |
| Override a readiness blocker, with a reason | `billing.override` | owner, manager (FIN-02 says "a manager") |
| Issue an invoice | `invoices.issue` | owner, accounting (WF-04 C) |

- **Nobody approves a charge they proposed.** Exception: an owner who is the only member.
- **Every action is audited** (IDs and codes only). An issued invoice's amounts never change (FIN-05).

### 2. A charge line

- **Fields:**
  - the load;
  - the type (below);
  - an optional description;
  - quantity: `NUMERIC(12,3)`, default 1;
  - unit amount: `NUMERIC(14,2)`;
  - amount: `NUMERIC(14,2)` = quantity × unit amount, **rounded half-up to the cent once**, then stored;
  - currency: CAD or USD (explicit, never assumed);
  - taxable flag: **entered by the person, never decided by FleetOps** (A-14);
  - status: proposed → approved or rejected; an approved charge can only be voided with a reason, while not
    invoiced;
  - proposed by, approved by, times, version.
- **History:** every change appends a row to `charge_event`, so the history is complete.
- **Money rules:** money is never floating point (AGENTS.md). Totals are always per currency (CR-17), and no
  conversion happens without an entered exchange rate.

### 3. Charge types (to validate with the carrier)

| Type | How the amount is set |
| --- | --- |
| Line haul | The agreed freight rate (entered) |
| Fuel surcharge | Entered; a formula only when the carrier gives one |
| Detention | Slice B: from stop events and the customer's contract terms. Entered by hand until then, with evidence |
| Layover | Contract daily amount (entered) |
| Lumper | Receipt-supported amount; a lumper receipt becomes a required document for that load |
| Extra stop | Agreed amount per stop |
| TONU (truck ordered, not used) | Agreed amount |
| Tolls | Actual expense |
| Border-related fees | Documented expense. Which fees are allowed waits for XB-01 |
| Driver assistance, redelivery | Agreed amount |
| Other | A description and evidence are required |

FleetOps never invents a rate, a tax or a contract term.

### 4. Readiness once charges exist (A3b)

`CHARGES_NOT_ENTERED` is replaced by deterministic checks:
- `LINE_HAUL_MISSING` (blocker): no approved line haul;
- `CHARGES_PENDING` (blocker; details list the charges);
- `CURRENCY_MISMATCH` (blocker): a charge isn't in the customer's billing currency, since one invoice has one
  currency (CR-17);
- `CHARGE_EVIDENCE_MISSING` (blocker): for types that need a receipt.

When all charges are approved and none of these apply, the charge check is met. The other checks still apply.

### 5. Concurrency and idempotency

- Every command is idempotent (CR-14) and carries the charge's `version` (`stale-version` otherwise).
- Approving locks the charge row, so two approvals at once give one outcome.

## Not decided here

- Detention rules: slice B, with contract terms.
- Invoices, numbering and tax: slice C, A-14.
- Factoring: slice D, A-11.

## Consequences

- Good: the money path is explicit, auditable and exact; readiness can name every missing piece.
- Cost: two tables and four permissions; carrier input is needed on the types and the approvers.
