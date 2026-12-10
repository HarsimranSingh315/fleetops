package ca.fleetops.dispatch.domain;

import java.util.List;

/**
 * Which stop event comes next on a dispatched load (WF-03, #91; DSP-10, office side). Stops are visited in
 * sequence: arrive at a stop, depart from it, then the next stop. The next event is the first stop without a
 * departure: its arrival if it has none, otherwise its departure. When every stop has departed, nothing is next.
 */
public final class StopProgress {

    /** A stop as far as progress is concerned, in sequence order. */
    public record Stop(int sequence, boolean arrived, boolean departed) {
    }

    /** The next event: on which stop (its sequence) and whether it is an arrival. */
    public record Next(int sequence, String eventType) {
    }

    private StopProgress() {
    }

    /** The next event, or null when all stops have departed. */
    public static Next next(List<Stop> stopsInSequence) {
        for (Stop stop : stopsInSequence) {
            if (!stop.departed()) {
                return new Next(stop.sequence(), stop.arrived() ? "departed" : "arrived");
            }
        }
        return null;
    }
}
