# ADR-0023: Charge lines: proposing, approving and keeping money exact

- **Status:** **Accepted in direction for synthetic development**, 12 Dec 2026 (founder, #117). Refinements in
  sections 6–9 **decided** by the founder on 12 Dec 2026 (#121): the sole-approver exception is allowed (off by
  default, owner only, reason, audited, automatic suspension); zero and negative amounts are refused, including
  positive calculations that round to zero. Charge types, approvers and carrier-specific policies still need
  **carrier validation**. Implementation: #122 (section 10).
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

- **Nobody approves a charge they proposed.** The earlier "owner who is the only member" exception is replaced
  by the sole-approver policy in section 6.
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
  - status: see the lifecycle in section 7;
  - optional stop, period start and end, external reference and evidence documents (section 8);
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

## 6. Approval separation and the sole-approver policy (refinement, #121)

- The database refuses an approval where the approver is the proposer (a check in the approve command and a
  `CHECK (approved_by IS DISTINCT FROM proposed_by OR self_approved)` on the row).
- **Problem:** a company with one owner and four drivers has one person with `charges.approve`. If the owner
  proposes, nobody can approve, and the load can never be invoiced.
- **Proposed policy (off by default, never turned on silently):**
  - an organization setting "Allow self-approval when I am the only approver", turned on only by an owner, with a
    reason, audited (`billing.self_approval_enabled` / `disabled`);
  - it applies only when, at the moment of approval, the proposer is the **only active member holding
    `charges.approve`**. Adding a second approver makes it stop applying at once, with no change to the setting;
  - each such approval needs a reason, is stored with `self_approved = true`, is audited as
    `charge.self_approved`, and is shown on the charge, in Load 360 and on the invoice review;
  - the simpler fix is always offered first: give `charges.approve` to a second person.
- Founder decision: allow this policy at all (recommended, for small carriers), or never allow self-approval.

## 7. Lifecycle (refinement, #121)

| From | Action | To | Who | Notes |
| --- | --- | --- | --- | --- |
| — | propose | proposed | `charges.propose` | |
| proposed | update | proposed | proposer or `charges.propose` | version + 1; the old values stay in `charge_event` |
| proposed | withdraw | withdrawn | proposer | before any decision; reason optional |
| proposed | approve | approved | `charges.approve`, not the proposer (section 6) | row locked; currency re-checked against the order's terms (ADR-0024) |
| proposed | reject | rejected | `charges.approve` | reason required: `not_supported_by_evidence`, `not_in_agreement`, `wrong_amount`, `duplicate`, `other` + text |
| approved | void | voided | `charges.approve` | reason required; only while not invoiced |
| approved | invoice | invoiced | slice C | final; changes after this are credit notes (slice C) |

- `rejected`, `withdrawn` and `voided` are final. They are kept, shown in history, and **never count** in
  readiness or totals. Only `proposed` charges block (`CHARGES_PENDING`). So a rejected detention never blocks an
  otherwise valid invoice.
- **Revising a rejected charge** creates a **new** proposed charge with `revises_charge_id` pointing to the
  rejected one. The chain is shown together; the duplicate check (section 8) ignores the charge it revises.
- Every transition writes one `charge_event` row and one audit event (IDs and codes only).

## 8. Duplicate submissions and possible duplicates (refinement, #121)

- **Duplicate submission** (the same request sent again): the idempotency key replays the first answer; no new
  charge (CR-14).
- **Possible duplicate** (two people enter the same charge): when proposing, FleetOps looks for an open or
  approved charge on the **same load and type** that also matches one of these:
  - the same stop (detention, extra stop, lumper, layover);
  - an overlapping period, half-open `[start, end)` (detention, layover);
  - the same external reference, such as a receipt number (case-insensitive, trimmed);
  - the same evidence document.
- **The amount alone never makes a duplicate.** Detention at stop 2 and detention at stop 3 are both accepted;
  two toll receipts with different numbers are both accepted.
- A possible duplicate is refused with `possible-duplicate` and the matching charges, unless the request says
  `confirmDuplicate: true` with a reason, which is audited.

## 9. Money rules and unsupported inputs (refinement, #121)

- Amounts are parsed **exactly** from the JSON text (Jackson `BigDecimal`), never through a binary float.
  Strings such as `"187.50"` are recommended for clients.
- **Quantity:** greater than 0, at most `999999999.999`, at most 3 decimal places.
- **Unit amount:** at most 2 decimal places; at most `999999999999.99` in size.
- **Amount** = quantity × unit amount, rounded **half-up to the cent once** (`0.125 × 1.00 = 0.13`). If the result
  does not fit `NUMERIC(14,2)`, the request is refused (`amount-too-large`), never truncated.
- **Refused, not rounded:** more decimal places than allowed, exponent notation (`1e3`), `NaN`, empty values,
  currencies other than CAD and USD, a currency other than the order's terms (`currency-mismatch`).
- **Zero and negative amounts:** refused in A3a (`invalid-charge`). Discounts and credits come with credit notes
  in slice C. Founder decision: confirm, or allow negative lines for discounts.
- Not supported in A3a: tax calculation (the taxable flag is entered), exchange rates, charges on an invoiced load
  (slice C), charges on another company's load (404).

### Tests to write (#122)

`FIN01_quantityTimesUnitIsRoundedHalfUpOnce`, `FIN01_fractionalQuantitiesAreExact`,
`FIN01_tooManyDecimalPlacesAreRefusedNotRounded`, `FIN01_anAmountThatDoesNotFitIsRefused`,
`FIN01_zeroAndNegativeAmountsAreRefused`, `CR17_aChargeInAnotherCurrencyThanTheTermsIsRefused`,
`CR14_theSameProposalSentTwiceMakesOneCharge`, `FIN04_twoApprovalsAtOnceGiveOneOutcome`,
`SEC08_aStaleVersionIsRefusedAndNothingChanges`, `FIN04_nobodyApprovesTheirOwnCharge`,
`FIN04_selfApprovalNeedsThePolicyAndIsFlagged`, `FIN04_aPossibleDuplicateNeedsAConfirmation`,
`FIN04_detentionAtAnotherStopIsNotADuplicate`, `FIN02_rejectedAndVoidedChargesNeverBlockReadiness`,
`FIN04_aRevisionPointsToTheRejectedCharge`, `FIN04_approvalAfterTermsChangeRechecksTheCurrency`,
`SEC06_anotherCompanyCannotSeeOrChangeTheseCharges`, permission-matrix rows for every endpoint.

## 10. As built in A3a (#122)

- Tables `charge` (the line, its decisions and its version), `charge_event` (insert-only snapshot per change,
  written by trigger) and `billing_policy` (the sole-approver exception). The database itself refuses: amounts that
  aren't `round(quantity × unit amount, 2)`, zero or negative values, editing a charge that isn't proposed, any
  transition outside the table in section 7, rewriting an approval, and a decision by the proposer (except a
  flagged self-approval, or rejecting one's own proposal).
- **Rejecting one's own proposal is allowed** (it adds no money and works as "take it back", so a sole approver is
  never stuck with a wrong proposal). Approving one's own is not, except under section 6. `withdrawn` (section 7)
  is therefore not a separate status.
- Void reasons: `entry_error`, `duplicate`, `customer_disputed`, `other` (+ text).
- The approver roles are written once in SQL (`charge_approver_roles()`, used by the suspension trigger) and once
  in `RolePermissions`; a test fails if they differ.
- A role change or membership status change that touches an approver role suspends an enabled exception in the
  same transaction. The approval locks the policy row, so the two can't interleave.
- Amounts are returned as strings with fixed decimals ("187.50"). Exponent forms that are exact (`1e3`) are read
  as their exact value; anything with more decimal places than allowed is refused.
- Charges don't change readiness yet: `CHARGES_NOT_ENTERED` stays unknown until A3b.

## Not decided here

- Detention rules: slice B, with contract terms.
- Invoices, numbering and tax: slice C, A-14.
- Factoring: slice D, A-11.

## Consequences

- Good: the money path is explicit, auditable and exact; readiness can name every missing piece.
- Cost: two tables and four permissions; carrier input is needed on the types and the approvers.
