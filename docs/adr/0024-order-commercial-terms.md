# ADR-0024: Commercial terms are fixed per order, in versions

- **Status:** **Accepted in direction**, founder, 12 Dec 2026, for synthetic development (#120). Implementation in
  progress (#120). The terms values themselves still need carrier validation.
- **Founder decisions (12 Dec 2026):** capture version 1 when the billing customer is first assigned; immutable
  versions; amendments through `orders.terms`, initially owner and accounting, with a required reason; a
  non-blocking notice with an exact comparison when the profile differs; never apply profile changes to existing
  orders automatically; changing the customer after the first assignment is an audited amendment; terms locked
  after invoice issuance; existing orders without trustworthy historical terms **require review** (no invented
  history).
- **Requirements:** FIN-01, FIN-02, FIN-05, CR-14, CR-17, SEC-06, SEC-08. Change request: CR-32 (proposed).
- **Builds on:** ADR-0023 (charges), WF-04 A2 customer profiles (#113, PR #114).

## Context

PR #114 keeps every version of a customer profile in the insert-only `customer_revision` table, but nothing
points at a version yet. Billing readiness (#115) reads the customer's **current** row. What happens today:

| Date | Event | What readiness uses for the Dec 11 load |
| --- | --- | --- |
| Dec 10 | Customer profile: CAD, net 30, POD | CAD, net 30, POD |
| Dec 11 | Load delivered | CAD, net 30, POD |
| Dec 15 | Profile changed: USD, net 45, POD and BOL | **USD, net 45, POD and BOL** (wrong: the load was agreed in CAD) |

Two more gaps:
- The order's customer (`order_customer`) can be changed at any time, even after delivery, with no reason.
- An issued invoice (slice C) will need fixed terms to point at; the live profile can't be that.

## Decision (proposed)

### 1. A versioned terms record per order

A new billing-owned, **insert-only** table, `order_commercial_terms`:

| Column | Meaning |
| --- | --- |
| `organization_id`, `order_id`, `version` | One row per version; `version` starts at 1; unique per order |
| `customer_id`, `customer_revision_id` | The customer and the exact profile version the terms came from (composite foreign keys) |
| `billing_currency` | CAD or USD, or empty if the profile had none |
| `payment_terms_days` | 0–180, or empty |
| `required_documents` | The document types at that time (POD always) |
| `source` | `customer_profile` (copied from a revision) or `amendment` (fields changed by a person) |
| `reason_code`, `reason_text` | Required for every version after 1 (section 3) |
| `created_by_membership`, `created_at` | Who and when |

- The **current terms** of an order are its highest version. Earlier versions stay forever.
- Rows are never updated or deleted (privileges revoked, as for `customer_revision`). Forced RLS, composite
  foreign keys, the write-refusal trigger and audit (`order.terms_set`, IDs and codes only).
- Accessorial terms (detention free time and rate, layover) are **not** stored yet: the profile has no such
  fields and their values need carrier validation. The table gets columns for them in slice B by an additive
  migration, never by guessing now.

### 2. When terms are captured

**Decided:** version 1 is captured automatically when a customer is first set on the order, by copying the
customer's current revision. Later profile changes do **not** change existing orders.

### 3. Changing the terms of one order (amendments)

An amendment appends a new version. It needs:
- the permission `orders.terms` (owner and accounting, founder decision);
- the order's current terms `version` (`stale-version` otherwise; the order's terms row is locked while writing);
- an idempotency key (CR-14);
- a reason: `customer_profile_updated` (copy the latest revision), `customer_changed`, `agreed_with_customer`,
  `entry_error`, or `other` with a 1–200 character explanation.

Changing the order's customer after version 1 becomes an amendment with reason `customer_changed`.

### 4. Locked by an invoice

When slice C issues an invoice, the invoice stores the terms version it used **and copies** the currency, terms
and document list into its own immutable record. After that, amendments to that order are refused
(`terms-locked`); corrections go through a credit note in slice C. Until slice C exists, nothing is locked.

### 5. Readiness reads the order's terms, not the live profile

- No customer on the order: `BILLING_CUSTOMER_MISSING`, as today. **Existing orders keep no customer and no terms;
  nothing is back-filled with a guessed customer.**
- Missing payment terms or currency are checked on the order's terms.
- Required documents come from the order's terms.
- New informational check (not a blocker) `TERMS_DIFFER_FROM_PROFILE`: the customer's profile changed after the
  terms were captured; the details list each changed field (old and new). The action is "review and amend if
  agreed". Approved with CR-32.
- New blocker `ORDER_TERMS_REVIEW_REQUIRED`: the order has a customer but no terms version (orders from before this
  change).

### 6. Charges and terms (ADR-0023)

A charge in another currency than the order's terms is refused when proposed (`currency-mismatch`). If the terms
change after a charge was proposed, approval re-checks the currency and records the terms version it used.

### 7. Migration

Additive, and **no history is invented**. Orders that already have a customer from A2 get **no** terms row:
readiness reports the blocker `ORDER_TERMS_REVIEW_REQUIRED`, and a person with `orders.terms` confirms version 1
from the customer's current profile with reason `reviewed_existing_order` (the review action). Orders without a
customer get nothing.

## Tests to write (implementation PR)

- `FIN02_aProfileChangeAfterDeliveryDoesNotChangeTheLoadsTerms` (the Dec 10/11/15 example above).
- `FIN02_amendingTermsNeedsAReasonAndKeepsTheEarlierVersion`.
- `SEC08_twoAmendmentsAtOnceGiveOneNewVersionAndOneStaleVersion` (concurrency, two connections).
- `CR14_theSameAmendmentSentTwiceMakesOneVersion`.
- `FIN02_anOrderWithoutACustomerHasNoTermsAndIsNotReady`.
- `FIN02_changingTheCustomerIsAnAmendmentWithAReason`.
- `SEC06_anotherCompanyCannotReadOrAmendTheseTerms` and the permission matrix rows.
- `SEC08_termsRowsCannotBeUpdatedOrDeleted` (database).
- `FIN05_termsAreLockedOnceAnInvoiceUsesThem` (slice C).

## Consequences

- Good: old shipments keep the terms they were agreed under; every change is a visible, reasoned version; invoices
  have something fixed to point at.
- Cost: one more table and permission; staff must amend an order on purpose when a customer's terms change for
  work already booked.
