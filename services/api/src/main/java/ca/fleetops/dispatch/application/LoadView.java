package ca.fleetops.dispatch.application;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A load as the dispatch board shows it: its order's reference, both statuses, its stops in sequence, and
 * (WF-02) its current assignment, or null when unassigned. The order, the load and the assignment keep
 * separate statuses (CR-15): assigning doesn't change the load's status.
 */
public record LoadView(UUID loadId, String status, UUID orderId, String orderReference, String orderStatus,
        Instant createdAt, List<StopView> stops, AssignmentView assignment) {

    public record StopView(int sequence, String type, String locationLabel) {
    }

    /** The current assignment: who and what, for which window. Times are instants; timeZone is for showing them. */
    public record AssignmentView(UUID assignmentId, String status, UUID driverId, String driverName, UUID truckId,
            String truckUnitNumber, Instant start, Instant end, String timeZone) {
    }

    LoadView withStops(List<StopView> newStops) {
        return new LoadView(loadId, status, orderId, orderReference, orderStatus, createdAt, newStops, assignment);
    }
}
