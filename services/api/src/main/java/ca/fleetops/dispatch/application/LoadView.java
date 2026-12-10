package ca.fleetops.dispatch.application;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import ca.fleetops.dispatch.domain.ShownTime;

/**
 * A load as the dispatch board shows it: its order's reference, both statuses, its stops in sequence, and
 * (WF-02) its current assignment, or null when unassigned. The order, the load and the assignment keep
 * separate statuses (CR-15): assigning doesn't change the load's status.
 */
public record LoadView(UUID loadId, String status, UUID orderId, String orderReference, String orderStatus,
        Instant createdAt, List<StopView> stops, AssignmentView assignment) {

    public record StopView(int sequence, String type, String locationLabel) {
    }

    /**
     * The current assignment: who and what, for which window. {@code start} and {@code end} are instants; the
     * {@code *Local} and {@code *Offset} fields are the same times in the organization's zone, computed by the API
     * (#89), and {@code window} is the text to show, for example "May 4, 10:00–14:00 (UTC-06:00)".
     */
    public record AssignmentView(UUID assignmentId, String status, UUID driverId, String driverName, UUID truckId,
            String truckUnitNumber, Instant start, Instant end, String timeZone, String startLocal, String endLocal,
            String startOffset, String endOffset, String window) {

        static AssignmentView of(UUID assignmentId, String status, UUID driverId, String driverName, UUID truckId,
                String truckUnitNumber, Instant start, Instant end, String timeZone) {
            ZoneId zone = ZoneId.of(timeZone);
            return new AssignmentView(assignmentId, status, driverId, driverName, truckId, truckUnitNumber, start, end, timeZone,
                    ShownTime.local(start, zone), ShownTime.local(end, zone), ShownTime.offset(start, zone),
                    ShownTime.offset(end, zone), ShownTime.window(start, end, zone));
        }
    }

    LoadView withStops(List<StopView> newStops) {
        return new LoadView(loadId, status, orderId, orderReference, orderStatus, createdAt, newStops, assignment);
    }
}
