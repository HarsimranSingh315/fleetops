package ca.fleetops.dispatch.application;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A load as the dispatch board shows it (WF-01): its order's reference, both statuses, and its stops in
 * sequence. The order and the load keep separate statuses (CR-15).
 */
public record LoadView(UUID loadId, String status, UUID orderId, String orderReference, String orderStatus,
        Instant createdAt, List<StopView> stops) {

    public record StopView(int sequence, String type, String locationLabel) {
    }
}
