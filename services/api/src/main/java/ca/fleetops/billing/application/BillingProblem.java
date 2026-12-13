package ca.fleetops.billing.application;

/** A refusal from the billing module, answered as RFC 9457 problem details with a fixed code. */
public class BillingProblem extends RuntimeException {

    public enum Kind {
        ORGANIZATION_REQUIRED, NOT_ALLOWED, INVALID_PAGE,
        /** G-1 (#155): an action-required filter or sort value isn't one of the allowed values. */
        INVALID_FILTER,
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
        BILLING_CUSTOMER_MISSING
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
