# ADR-0028: Financial read authorization — separate "read money" from "propose a charge"

- **Status:** **Step 1 accepted** (founder, 14 Dec 2026: "approve ADR-0028 Step 1 with zero changes to existing access
  rights"), implemented in the PR that adds `charges.read` and `documents.financial.read`. **Step 2 is still proposed**:
  no access changes until the founder decides, with carrier input from UX-01.
- **Issue:** #104, #94. Inventory and findings: [financial-visibility.md](../engineering/financial-visibility.md).
- **Related:** ADR-0023 (charges), ADR-0027 (managers and billing blockers).

## Context

Findings FV-1 to FV-4: charge reads use the write permission `charges.propose` (so dispatchers read every charge
amount), financial documents are readable with `loads.view` (so managers and support can download rate confirmations
and receipts), and free text can carry amounts. Dispatchers legitimately propose, update and withdraw their own
charges and attach receipts.

## Proposal

### Step 1: make reading money its own permission, with **no change in who has it**

| New permission | Protects | Initial grant (= today exactly) |
| --- | --- | --- |
| `charges.read` | `GET /loads/{id}/charges`, `GET /loads/{id}/charges/{chargeId}` | owner, admin, dispatcher, accounting (today's `charges.propose`) |
| `documents.financial.read` | list entries and file content of `rate_confirmation`, `lumper_receipt`, `scale_ticket`, `other_receipt` | owner, admin, manager, dispatcher, support, accounting (today's `loads.view`) |

Charge commands keep their own permissions. A person who proposed a charge always gets that charge back in the
command's answer (the proposal workflow is unchanged). Without `documents.financial.read`, the document list still
shows that a financial document exists (type, version, time) so readiness makes sense, but not the file.

Step 1 changes no behaviour. It makes the next decision a one-line grant change with tests, instead of a hidden side
effect of another permission. Tests in step 1 prove the grants equal today's.

### Step 2: founder decisions, after UX-01 (each recorded here, with tests)

1. **Dispatchers and charge amounts.** Options: (a) keep `charges.read` for dispatchers (they often book the load and
   know the rate); (b) dispatchers read only the charges they proposed and the line haul of loads they own; (c) no
   charge amounts for dispatchers. (b) needs a row-level rule in `ChargeService`, not just a grant.
2. **Managers and support and financial documents.** Options: keep, or remove `documents.financial.read` from manager
   and support. Needed for ADR-0027's promise that managers don't see rates.
3. **Free text.** Assignment reasons on billing items are protected by ADR-0027 (point 5). Problem summaries,
   resolutions and charge reasons stay visible to who sees the record; the forms say "Don't write amounts here".
   Redacting free text automatically is not proposed (unreliable).

### Server-side rules (apply to both steps)

- Every rule is in the API services (`ChargeService`, `DocumentService`, `ActionRequired`, `WorkOwnership`), never
  only in the web app.
- A refused read returns 403 for an endpoint the role can never use, and 404 for a record hidden from this person, as
  today.
- The cross-tenant, permission matrix and audit catalogues include the new permissions.

## Tests (step 1, named for the traceability check)

- `SEC06_chargeReadsNeedChargesReadAndItsGrantEqualsTodaysProposers`
- `SEC06_financialDocumentsNeedFinancialReadAndOperationalDocumentsDoNot`
- `FIN02_proposingWithdrawingAndAttachingReceiptsStillWorkForDispatchers`
- Permission matrix rows for both permissions; `permission-matrix.md` updated.

## Options not chosen

- **Reuse `billing.read` for charge reads now.** Would silently remove charge reads from dispatchers today; not
  allowed without a decision.
- **Hide money only in the web app.** The API would still answer; not a protection.

## Consequences

- Two more permissions to test. The roles' real access is easier to reason about and to change after carrier
  feedback.
- Until step 2, dispatchers can read charge amounts and managers can download rate confirmations. That is today's
  behaviour, now written down.
