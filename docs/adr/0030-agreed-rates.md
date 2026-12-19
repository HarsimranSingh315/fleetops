# ADR-0030: Agreed rates for charge review and revenue recovery

- **Status:** **Proposed** (18 Dec 2026). Not approved. Nothing built. No backend, schema or commercial-terms change
  until the founder approves this ADR.
- **Issue:** #94 (PB-02b.1 found the gap; PB-08 revenue recovery needs it).
- **Builds on:** ADR-0023 (money as exact decimals), CR-17 (one currency per invoice, never added across currencies),
  the order commercial terms (versioned, immutable history), A4.2 rate-confirmation uploads.

## Context

An approver deciding on a charge should see what was agreed next to what is proposed. Today FleetOps can't show
that:

- Order terms hold the billing currency, payment terms and required documents. They hold **no rates**.
- A rate confirmation is stored as an uploaded file (A4.2). Its amounts are not structured data.
- Charges carry quantity, unit amount and amount as exact decimals, but nothing to compare them against.

So the charge panel shows the proposed calculation only. Inventing an "agreed" figure in the website, or reading
one out of a PDF without review, would give accounting a number nobody agreed to.

## Decision (proposed)

1. **Agreed rates are part of the order's commercial terms**, in the same versioned, immutable history. Each
   terms version may carry rate lines: charge type (the existing `ChargeRules` types), unit (`load`, `hour`,
   `mile`, `km`, `stop`, `each`), unit amount as an exact decimal, currency (must equal the terms' billing currency),
   free time for detention or layover in minutes, and an optional note.
2. **Where a rate line comes from is recorded:** `entered` (a person typed it), `rate_confirmation` (with the
   document ID and version it was taken from), or `customer_default` (copied from a customer's standard rates,
   when those exist). A person always confirms a line before it counts. Nothing is extracted automatically without
   review (see the competitor review's "what not to copy").
3. **Only people who may amend terms (`orders.terms`) add or change rate lines**, with a reason, as a new terms
   version. Old versions stay as they were.
4. **The API compares; the website only shows.** Each charge read gains an `agreement` block: the matching rate
   line (or none), the agreed amount for the charge's quantity, and the difference, computed in the API in the
   charge's currency. The website never recalculates money.
5. **Comparison never blocks on its own.** A difference is information for the approver and a signal for PB-08
   (revenue recovery). Blocking billing on a difference would be a new readiness rule and needs its own decision.
6. **Permissions don't change.** The `agreement` block appears only where the charge already appears (`charges.read`);
   rate lines appear in terms reads only for people who may read terms today.

## Options not chosen

- **Agreed amount typed on each charge:** easy, but the approver would compare the charge with itself.
- **Reading rates straight from rate-confirmation PDFs:** useful later as a suggestion; unsafe as the source of
  truth without a person confirming it.
- **A separate rate-card module now:** carriers in the pilot agree rates per load. Customer-level rate cards can
  feed `customer_default` later without changing this model.

## Consequences

- A new migration (rate lines per terms version), API changes to terms and charge reads, tests for currency rules,
  versioning, permissions and tenant isolation, and a terms form in the website (PB-02b.4).
- PB-08 can then find detention or accessorials that were agreed but never charged, and charges above the agreement.
- Until this is approved, the charge panel shows "No agreed rate recorded in FleetOps" and the proposed calculation.

## Questions for the founder and the carrier

1. Do carriers agree rates per load (rate confirmation), per customer, or both?
2. Which units matter first: per load, per mile or km, per hour of detention?
3. Who enters agreed rates today: dispatch when booking, or accounting when billing?

## Codex recommendations (18 Dec 2026), pending founder and carrier confirmation

Recorded as recommendations only. Nothing here is built until the founder approves this ADR and a carrier confirms
how they agree rates. They refine the proposal above; they do not replace the open questions.

| Topic | Recommendation |
| --- | --- |
| Per customer or per load | Both: a **customer rate template** (standard rates) and an **order-specific agreement snapshot** taken when the order is booked. |
| Which one wins | An order-specific agreement that a person has **explicitly confirmed** takes precedence over the customer template. An override is always explicit, never inferred. |
| Missing agreement | The charge shows **"Agreement not recorded"**. Nothing is guessed. |
| Units | Flat per load, per mile, per kilometre and per hour first. |
| Who enters, who checks | Dispatch enters the agreed rates at booking; accounting verifies them. Changes are **versioned amendments with a reason**. |
| Currency | CAD and USD kept separate. **No automatic currency conversion.** |
| Rates read from documents | A rate taken from a rate confirmation or other document counts only after a person confirms it. |
| Totals | Show **agreed**, **proposed** and **approved** totals separately. |
| Revenue recovery | Detect missing charges (agreed but never charged) and unexpected charges (charged but not agreed), and calculate potential missed revenue (PB-08). |

Effect on the proposal above, if approved: decision 2's `customer_default` source becomes the customer rate
template; decision 1's rate lines become the order-specific snapshot; units add `km` and `hour` as first units; the
charge panel's "No agreed rate is recorded" text becomes "Agreement not recorded".
