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
        Instant createdAt, List<StopView> stops, AssignmentView assignment, NextEventView nextEvent) {

    /**
     * A stop in sequence. WF-03: when the office recorded arriving and departing, as instants and as text to
     * show in the organization's zone ("Dec 10, 08:15 (UTC-06:00)"); null while not recorded. #95:
     * {@code arrivedOutsideWindow} and {@code departedOutsideWindow} are true when that time is before or after
     * the assignment's window. A warning, not a refusal: trucks are often early or late.
     */
    public record StopView(UUID stopId, int sequence, String type, String locationLabel, Instant arrivedAt,
            String arrived, Instant departedAt, String departed, boolean arrivedOutsideWindow, boolean departedOutsideWindow) {

        StopView withWindow(AssignmentView assignment) {
            return new StopView(stopId, sequence, type, locationLabel, arrivedAt, arrived, departedAt, departed,
                    AssignmentView.outside(arrivedAt, assignment), AssignmentView.outside(departedAt, assignment));
        }
    }

    /**
     * WF-03: the event the office can record next on a dispatched or in-transit load; null otherwise. #95:
     * {@code suggestedLocal} is the time to fill in, as a local time in the organization's zone
     * ("2026-12-12T00:10"): now, or the previous event's time if that is later. Computed by the API, so the
     * website never converts time zones.
     */
    public record NextEventView(UUID stopId, int sequence, String stopType, String eventType, String suggestedLocal) {
    }

    /**
     * The current assignment: who and what, for which window. {@code start} and {@code end} are instants; the
     * {@code *Local} and {@code *Offset} fields are the same times in the organization's zone, computed by the API
     * (#89), and {@code window} is the text to show, for example "May 4, 10:00–14:00 (UTC-06:00)".
     */
    public record AssignmentView(UUID assignmentId, String status, UUID driverId, String driverName, UUID truckId,
            String truckUnitNumber, Instant start, Instant end, String timeZone, String startLocal, String endLocal,
            String startOffset, String endOffset, String window, String heldUntil) {

        /**
         * {@code heldUntil} (#95): the end of the window as text to show ("Dec 30, 23:25 (UTC-06:00)"). The
         * driver's and truck's bookings last until then, also after delivery, until the release rule is decided
         * (#94): the board says so instead of implying they are free.
         */
        static AssignmentView of(UUID assignmentId, String status, UUID driverId, String driverName, UUID truckId,
                String truckUnitNumber, Instant start, Instant end, String timeZone) {
            ZoneId zone = ZoneId.of(timeZone);
            return new AssignmentView(assignmentId, status, driverId, driverName, truckId, truckUnitNumber, start, end, timeZone,
                    ShownTime.local(start, zone), ShownTime.local(end, zone), ShownTime.offset(start, zone),
                    ShownTime.offset(end, zone), ShownTime.window(start, end, zone), ShownTime.at(end, zone));
        }

        /** True when {@code time} is before the window's start or after its end. */
        static boolean outside(Instant time, AssignmentView assignment) {
            return time != null && assignment != null && (time.isBefore(assignment.start()) || time.isAfter(assignment.end()));
        }
    }

    LoadView withStops(List<StopView> newStops, NextEventView next) {
        return new LoadView(loadId, status, orderId, orderReference, orderStatus, createdAt, newStops, assignment, next);
    }
}
