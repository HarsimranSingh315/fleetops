package ca.fleetops.dispatch.application;

/**
 * A refusal from the dispatch module, answered as RFC 9457 problem details with a fixed code. A few kinds
 * carry a plain-English detail built by FleetOps itself (never from input), for example which load already
 * has the truck in that window.
 */
public class DispatchProblem extends RuntimeException {

    public enum Kind {
        ORGANIZATION_REQUIRED,
        NOT_ALLOWED,
        NOT_FOUND,
        REFERENCE_TAKEN,
        /** WF-02: the load already has a current assignment. */
        ALREADY_ASSIGNED,
        /** WF-02: the driver or truck is booked or out of service in that window; the detail says which. */
        RESOURCE_UNAVAILABLE
    }

    private final Kind kind;
    private final String detail;

    public DispatchProblem(Kind kind) {
        this(kind, null);
    }

    public DispatchProblem(Kind kind, String detail) {
        super(kind.name());
        this.kind = kind;
        this.detail = detail;
    }

    public Kind kind() {
        return kind;
    }

    /** A FleetOps-built explanation, or null for the fixed text. */
    public String detail() {
        return detail;
    }
}
