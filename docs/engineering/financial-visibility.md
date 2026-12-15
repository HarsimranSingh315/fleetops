# Financial visibility — who can read money, rates and financial text today

- **Status:** inventory of `main` at ad20d4a (13 Dec 2026), read from the controllers and services. Updated for
  [ADR-0028](../adr/0028-financial-read-authorization.md) step 1 (14 Dec 2026): the charge reads and financial
  document files now use their own read permissions, **granted to exactly the same roles**, so every ✓ below is
  unchanged.
- **Why:** Codex review of #165. Hiding amounts on the Action Required screen means little if the same money can be
  read through another endpoint.
- **Roles and permissions** come from `RolePermissions` (see [permission-matrix.md](permission-matrix.md)).
  `charges.propose`: owner, admin, dispatcher, accounting. `billing.read`: owner, admin, accounting.
  `loads.view`: owner, admin, manager, dispatcher, support, accounting. Drivers have none of these.

## 1. Endpoints that return financial information

✓ = this role can read it today. "Money" means amounts, unit amounts, totals or rates.

| Endpoint | Gate | What it returns that is financial | owner | admin | manager | dispatcher | support | accounting |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `GET /api/v1/loads/{id}/charges` | `charges.read` (same roles as `charges.propose`) | Every charge of the load: type, quantity, **unit amount, amount**, currency, reason, evidence; **totals** per currency | ✓ | ✓ | | ✓ | | ✓ |
| `GET /api/v1/loads/{id}/charges/{chargeId}` | `charges.read` | One charge with the same fields and its history | ✓ | ✓ | | ✓ | | ✓ |
| `POST`/`PUT` charge commands | `charges.propose` / `charges.approve` | The saved charge's amount and currency (only for the charge being changed) | ✓ | ✓ | | ✓ (propose, update, withdraw) | | ✓ |
| `GET /api/v1/billing/readiness` | `billing.read` | Per load: charge amounts per currency (approved, pending), per-charge actions | ✓ | ✓ | | | | ✓ |
| `GET /api/v1/work/action-required` | `loads.view`, items filtered | Billing items, `amounts` and `blocked` (revenue at risk) **only with `billing.read`**; without it, billing items are left out and `blocked` is null | ✓ | ✓ | operational only | operational only | operational only | ✓ |
| `GET /api/v1/work/items/{id}/assignment` | `loads.view` + item visible (#163) | Free-text **reasons** of assignments. For billing items only people with `billing.read` can see the item | ✓ | ✓ | operational only | operational only | operational only | ✓ |
| `GET /api/v1/loads/{id}/documents` and `.../content` | `loads.view`; financial files also `documents.financial.read` (same roles) | The list and the **files** of every type, including `rate_confirmation`, `lumper_receipt`, `scale_ticket`, `other_receipt` (these show rates and amounts) | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `GET /api/v1/loads/{id}/problems` and `/{problemId}` | `loads.view` | Free-text `summary`, `resolution`, `reason` (a rate dispute may mention an amount) | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `GET /api/v1/billing/policy` | `charges.approve` | Self-approval policy and its reason (no money) | ✓ | | | | | ✓ |
| `GET /api/v1/customers`, `/{id}`, `/orders/{id}/customer` | `customers.view` | Billing currency, payment terms in days, required documents, billing instructions (free text). **No rates.** | ✓ | ✓ | ✓ | ✓ | | ✓ |
| `GET /api/v1/orders/{id}/terms` | `customers.view` | Billing currency, payment terms in days, required documents, reasons. **No rates.** | ✓ | ✓ | ✓ | ✓ | | ✓ |
| Audit log | operator only (script) | Codes only, no free text, no amounts | | | | | | |

Not financial: loads, stops, assignments, availability, members, invitations, `/me`.

## 2. Findings

| ID | Finding | Effect |
| --- | --- | --- |
| FV-1 | Charge reads were gated by `charges.propose`, a **write** permission (since ADR-0028 step 1: `charges.read`, same roles). Dispatchers can read every charge amount, unit amount and total on any load, while the Action Required list hides the same money from them. | Two different answers to "may a dispatcher see money?" |
| FV-2 | Financial documents (rate confirmations, receipts) are readable with `loads.view` (since step 1: `documents.financial.read`, same roles), so **manager and support** can download rates. | ADR-0027's "rates stay hidden from managers" is not true today through documents |
| FV-3 | Free text can carry money: assignment reasons, problem summaries and resolutions, charge reasons, customer billing instructions. | Hiding fields doesn't hide what people type |
| FV-4 | `charges.propose` is also legitimately needed by dispatchers to propose, update and withdraw their own charges and attach receipts. | Any fix must keep that workflow |

## 3. What stays true

- The API decides. The web app never hides money as its only protection; every rule here is applied server-side.
- No permission changes without a founder decision recorded in an ADR and tests (AGENTS.md §4).
- Whether dispatchers should see rates is a **carrier question**: in many carriers dispatchers book loads and know
  the rate. UX-01 asks it (interview, testing package §9).
