package ca.fleetops.billing.application;

/** A refusal from the billing module, answered as RFC 9457 problem details with a fixed code. */
public class BillingProblem extends RuntimeException {

    public enum Kind {
        ORGANIZATION_REQUIRED, NOT_ALLOWED, INVALID_PAGE,
        /** WF-04 A2: the customer or the order isn't in this organization. */
        NOT_FOUND,
        /** The customer chosen for an order isn't in this organization. */
        CUSTOMER_NOT_FOUND,
        /** Another customer already uses this reference. */
        REFERENCE_TAKEN,
        /** An inactive customer can't be chosen for an order. */
        CUSTOMER_INACTIVE,
        /** An update needs the version the form was opened with. */
        VERSION_REQUIRED,
        /** WF-04 A2.1: changing an order's billing customer is an amendment; send expectedTermsVersion. */
        TERMS_AMENDMENT_REQUIRED,
        /** The reason for new order terms is missing or not allowed here. */
        INVALID_TERMS_REASON,
        /** The customer's profile already matches the order's terms: nothing to amend. */
        TERMS_UNCHANGED,
        /** The order has no billing customer, so it has no terms. */
        BILLING_CUSTOMER_MISSING,
        /** WF-04 A3a: only a proposed charge can be changed, approved or rejected. */
        CHARGE_NOT_PROPOSED,
        /** Only an approved charge can be voided. */
        CHARGE_NOT_APPROVED,
        /** Only a rejected charge of the same load can be revised. */
        CHARGE_NOT_REVISABLE,
        /** This rejected charge already has a revision. */
        CHARGE_ALREADY_REVISED,
        /** The charge's currency isn't the order's terms currency (CR-17). */
        CURRENCY_MISMATCH,
        /** Approval needs the order's commercial terms with a currency. */
        ORDER_TERMS_REQUIRED,
        /** The proposer can't approve their own charge here. */
        SELF_APPROVAL_NOT_ALLOWED,
        /** A self-approval under the exception needs a reason. */
        SELF_APPROVAL_REASON_REQUIRED,
        /** The exception can be turned on only while the owner is the only member who can approve. */
        SOLE_APPROVER_REQUIRED,
        /** The reason for a rejection, void or policy change is missing or not allowed. */
        INVALID_DECISION_REASON
    }

    private final Kind kind;

    public BillingProblem(Kind kind) {
        super(kind.name());
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
