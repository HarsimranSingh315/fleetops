package ca.fleetops.billing.application;

/** A refusal from the billing module, answered as RFC 9457 problem details with a fixed code. */
public class BillingProblem extends RuntimeException {

    public enum Kind {
        ORGANIZATION_REQUIRED, NOT_ALLOWED, INVALID_PAGE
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
