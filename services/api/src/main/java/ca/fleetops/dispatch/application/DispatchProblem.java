package ca.fleetops.dispatch.application;

/** A refusal from the dispatch module, answered as RFC 9457 problem details with a fixed code. */
public class DispatchProblem extends RuntimeException {

    public enum Kind {
        ORGANIZATION_REQUIRED,
        NOT_ALLOWED,
        NOT_FOUND,
        REFERENCE_TAKEN
    }

    private final Kind kind;

    public DispatchProblem(Kind kind) {
        super(kind.name());
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
