package ca.fleetops.dispatch.domain;

/** What was wrong with an entered stop event (WF-03). The API turns it into a 400 with a fixed code. */
public class InvalidEvent extends RuntimeException {

    public enum Problem {
        /** The type isn't "arrived" or "departed". */
        TYPE,
        /** The time is missing or unreadable. */
        TIME,
        /** A local time skipped by the spring clock change. */
        TIME_SKIPPED,
        /** More than 10 minutes in the future. */
        IN_FUTURE,
        /** Earlier than the load's previous event. */
        BEFORE_PREVIOUS
    }

    private final Problem problem;

    public InvalidEvent(Problem problem) {
        super("Invalid stop event: " + problem);
        this.problem = problem;
    }

    public Problem problem() {
        return problem;
    }
}
