# ADR-0023: Charge lines: proposing, approving and keeping money exact

- **Status:** **Accepted in direction for synthetic development**, 12 Dec 2026 (founder, #117). Refinements in
  sections 6–9 proposed on #121. Charge types, approvers and carrier-specific policies still need **carrier
  validation**. Not implemented (implementation: #122).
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

**As built (A3b, #135):** rejected, withdrawn and voided charges are never read. The line haul must be approved
*in the order terms' currency*. Each check lists the affected charge IDs, the roles that can resolve it (read from
the permission matrix) and the next actions, plus those the caller may take now. Totals are per currency for each
load and for the page. "Needs evidence" means lumper and other (§3); which types need evidence is pending carrier
validation, and receipts can't be uploaded yet (documents hold PODs only), so a lumper charge stays blocked until
receipt documents exist. Problems and tax stay unknown, so no load is ready yet.

**As built (A3b.1, #140, after the Codex review):** evidence is verified, not just present. It must be a document
the documents module stored for the same load (so the same organization; only files that passed the virus scan get a
row, and rows are never changed) and of a type that fits the charge: a lumper charge needs a `lumper_receipt`, an
"other" charge an `other_receipt` or `scale_ticket` (#138). A POD never counts. A wrong type is refused when the
charge is saved (`400 evidence-wrong-type`) and readiness checks again, so an older charge that points to a POD still
shows the blocker. Actions are worked out per affected charge by one rule class (`ChargeEligibility`) that the
commands also use: role, status, the proposer-only withdrawal, independent approval and the sole-approver exception,
and the order's current terms. Each affected charge comes back with its version (to send as the expected version),
its permitted actions, and whether approving would be a self-approval. A check offers a charge action only when it is
allowed on at least one affected charge.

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

## 10. Sole-approver exception, as built (#122 follow-up; founder decisions on #121, 12 Dec 2026)

- `billing_policy` per organization, off by default. Only an owner (`billing.policy`) turns it on, with a reason,
  and only while they are the only active member holding a role that may approve charges. Turning it on or off and
  its suspension are audited (`billing.self_approval_enabled`, `_disabled`, `_suspended`).
- Adding or removing an approver role, or changing a membership's status, suspends an enabled exception in the
  same transaction (database trigger). It stays off until an owner turns it on again, even if the organization is
  back to one approver.
- A self-approval needs `selfApprovalReason`. The charge trigger re-checks the policy under a lock on the policy
  row, so a concurrent membership change either waits or wins, and the approval is then refused. The charge
  carries `self_approved` and the reason for good; the audit code is `self_approved`.
- The approver roles are written once in SQL (`charge_approver_roles()`) and once in `RolePermissions`; a test fails
  if they differ.
- Serialization (V202612121700, Codex review): every approver-role or membership-status change first creates the
  policy row if it is missing and locks it, as activation and self-approval do. So the two orders of a race both end
  safely, also when the policy was off or absent: a change after activation suspends it; an activation after a
  change counts two approvers and is refused.
- Withdrawing (the proposer, no reason, not revisable) and rejecting (an approver, a reason code, revisable) stay
  separate actions and statuses.

## Not decided here

- Detention rules: slice B, with contract terms.
- Invoices, numbering and tax: slice C, A-14.
- Factoring: slice D, A-11.

## Consequences

- Good: the money path is explicit, auditable and exact; readiness can name every missing piece.
- Cost: two tables and four permissions; carrier input is needed on the types and the approvers.
