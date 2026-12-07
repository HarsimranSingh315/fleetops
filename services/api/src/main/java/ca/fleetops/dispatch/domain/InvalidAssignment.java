package ca.fleetops.dispatch.domain;

/** What was wrong with an entered assignment (WF-02). The API turns it into a 400 with a fixed code. */
public class InvalidAssignment extends RuntimeException {

    public enum Problem {
        /** A start or end is missing or unreadable, the end isn't after the start, or the window is over 14 days. */
        WINDOW,
        /** A local time that doesn't exist in the organization's time zone that day (clocks spring forward). */
        TIME_SKIPPED,
        /** The driver or truck isn't one of this organization's active resources. */
        RESOURCE
    }

    private final Problem problem;

    public InvalidAssignment(Problem problem) {
        super("Invalid assignment: " + problem);
        this.problem = problem;
    }

    public Problem problem() {
        return problem;
    }
}
