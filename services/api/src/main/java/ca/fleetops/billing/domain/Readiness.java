package ca.fleetops.billing.domain;

import java.util.ArrayList;
import java.util.List;

/**
 * Whether a delivered load can be billed (FIN-02), as a list of checks with structured codes (WF-04 A1,
 * #103). Each check is met, a blocker, or unknown. A load is ready only when every check is met; while
 * FleetOps doesn't hold customer requirements, charges, problems or financial details, those checks are
 * unknown, so no load is ready yet. That is on purpose: never "ready" while something is unknown.
 */
public final class Readiness {

    public enum State {
        MET, BLOCKER, UNKNOWN
    }

    /** Stable codes for the website to explain and, later, to offer the action that resolves them. */
    public enum Code {
        DELIVERED,
        POD_RECEIVED,
        POD_MISSING,
        /** No customer billing profile yet (WF-04 A2, DOC-05). */
        CUSTOMER_REQUIREMENTS_UNKNOWN,
        /** No charge lines yet (WF-04 A3, FIN-01). */
        CHARGES_NOT_ENTERED,
        /** No problem records yet (WF-04 A4, DSP-11). */
        PROBLEMS_NOT_TRACKED,
        /** Billing currency, terms and tax setup aren't held yet (FIN-03, A-14). */
        FINANCIAL_INFORMATION_INCOMPLETE
    }

    public record Check(Code code, State state) {
    }

    public record Result(boolean ready, List<Check> checks) {
    }

    private Readiness() {
    }

    /** The checks for one delivered load. {@code podVersion} is null when no POD is stored. */
    public static Result of(Integer podVersion) {
        List<Check> checks = new ArrayList<>();
        checks.add(new Check(Code.DELIVERED, State.MET));
        checks.add(podVersion == null ? new Check(Code.POD_MISSING, State.BLOCKER) : new Check(Code.POD_RECEIVED, State.MET));
        checks.add(new Check(Code.CUSTOMER_REQUIREMENTS_UNKNOWN, State.UNKNOWN));
        checks.add(new Check(Code.CHARGES_NOT_ENTERED, State.UNKNOWN));
        checks.add(new Check(Code.PROBLEMS_NOT_TRACKED, State.UNKNOWN));
        checks.add(new Check(Code.FINANCIAL_INFORMATION_INCOMPLETE, State.UNKNOWN));
        boolean ready = checks.stream().allMatch(c -> c.state() == State.MET);
        return new Result(ready, List.copyOf(checks));
    }
}
