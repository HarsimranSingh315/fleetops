package ca.fleetops.dispatch.domain;

/** What was wrong with an entered order (WF-01). The API turns it into a 400 with a fixed code. */
public class InvalidOrder extends RuntimeException {

    public enum Problem {
        /** The reference is empty, longer than 40 characters, or has control characters. */
        REFERENCE,
        /** Fewer than 2 or more than 20 stops, an unknown stop type, or not pickup first and delivery last. */
        STOPS,
        /** A stop's location is empty, longer than 80 characters, or has control characters. */
        LOCATION
    }

    private final Problem problem;

    public InvalidOrder(Problem problem) {
        super("Invalid order: " + problem);
        this.problem = problem;
    }

    public Problem problem() {
        return problem;
    }
}
