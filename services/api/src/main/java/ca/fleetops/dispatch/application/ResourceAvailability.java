package ca.fleetops.dispatch.application;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.dispatch.domain.BookingWindow;

/**
 * Which drivers and trucks are free for a window (WF-02, DSP-03/DSP-04), for the assignment panel, and the
 * plain-English reasons when they aren't. Reads only the selected organization (row-level security).
 */
@Service
public class ResourceAvailability {

    public record ResourceView(UUID id, String name, String status, String reason) {
    }

    public record AvailabilityView(String timeZone, Instant start, Instant end, List<ResourceView> drivers,
            List<ResourceView> trucks) {
    }

    /** An active booking that overlaps a window. {@code loadReference} is null for out-of-service rows. */
    record Conflict(String resourceType, UUID resourceId, String bookingType, String loadReference, Instant start, Instant end) {
    }

    static final String AVAILABLE = "available";
    static final String BUSY = "busy";
    static final String OUT_OF_SERVICE = "out_of_service";

    private static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.ENGLISH);
    private static final DateTimeFormatter TIME_ZONE = DateTimeFormatter.ofPattern("HH:mm z", Locale.ENGLISH);
    private static final DateTimeFormatter DAY_TIME_ZONE = DateTimeFormatter.ofPattern("MMM d, HH:mm z", Locale.ENGLISH);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final LoadBoard board;

    public ResourceAvailability(JdbcTemplate jdbc, TransactionTemplate transactions, LoadBoard board) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.board = board;
    }

    /** The active drivers and trucks with their status for [start, end), given as local times in the organization's zone. */
    public AvailabilityView check(String start, String end) {
        return transactions.execute(status -> {
            board.requireMayView();
            ZoneId zone = timeZone();
            BookingWindow window = BookingWindow.ofLocal(start, end, zone);
            List<Conflict> conflicts = conflicts(window, null, null);
            List<ResourceView> drivers = jdbc.query(
                    "SELECT id, display_name FROM fleetops.driver WHERE status = 'active' ORDER BY display_name, id",
                    (rs, n) -> resource("driver", rs.getObject(1, UUID.class), rs.getString(2), conflicts, zone));
            List<ResourceView> trucks = jdbc.query(
                    "SELECT id, unit_number FROM fleetops.truck WHERE status = 'active' ORDER BY unit_number, id",
                    (rs, n) -> resource("truck", rs.getObject(1, UUID.class), rs.getString(2), conflicts, zone));
            return new AvailabilityView(zone.getId(), window.start(), window.end(), drivers, trucks);
        });
    }

    /** The selected organization's time zone. Inside a transaction. */
    ZoneId timeZone() {
        String zone = jdbc.queryForObject("SELECT time_zone FROM fleetops.organization WHERE id = fleetops.current_org_id()",
                String.class);
        return ZoneId.of(zone);
    }

    /**
     * Active bookings overlapping {@code window}, oldest window first: all of them, or only those of
     * {@code driverId} and {@code truckId} when given. Inside a transaction.
     */
    List<Conflict> conflicts(BookingWindow window, UUID driverId, UUID truckId) {
        boolean all = driverId == null && truckId == null;
        String sql = """
                SELECT b.resource_type, b.resource_id, b.booking_type, o.reference, lower(b.window_range), upper(b.window_range)
                FROM fleetops.resource_booking b
                LEFT JOIN fleetops.load_assignment a ON a.organization_id = b.organization_id AND a.id = b.assignment_id
                LEFT JOIN fleetops.freight_load l ON l.organization_id = a.organization_id AND l.id = a.load_id
                LEFT JOIN fleetops.freight_order o ON o.organization_id = l.organization_id AND o.id = l.order_id
                WHERE b.status = 'active'
                  AND b.window_range && tstzrange(?::timestamptz, ?::timestamptz, '[)')
                """ + (all ? "" : " AND (b.driver_id = ? OR b.truck_id = ?)") + " ORDER BY lower(b.window_range), b.id";
        List<Object> args = new ArrayList<>(List.of(utc(window.start()), utc(window.end())));
        if (!all) {
            args.add(driverId);
            args.add(truckId);
        }
        return jdbc.query(sql, (rs, n) -> new Conflict(rs.getString(1), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getString(4), rs.getTimestamp(5).toInstant(), rs.getTimestamp(6).toInstant()), args.toArray());
    }

    /** "Truck S-101 is out of service (Mar 2, 08:00–12:00 MST)." for a 409 answer. */
    String sentence(String kind, String name, Conflict conflict, ZoneId zone) {
        String what = ("driver".equals(kind) ? "Driver " : "Truck ") + name;
        String when = range(conflict.start(), conflict.end(), zone);
        return "out_of_service".equals(conflict.bookingType())
                ? what + " is out of service (" + when + ")."
                : what + " is already assigned to " + conflict.loadReference() + " (" + when + ").";
    }

    private ResourceView resource(String kind, UUID id, String name, List<Conflict> conflicts, ZoneId zone) {
        Conflict outOfService = null;
        Conflict busy = null;
        for (Conflict c : conflicts) {
            if (c.resourceType().equals(kind) && c.resourceId().equals(id)) {
                if ("out_of_service".equals(c.bookingType()) && outOfService == null) {
                    outOfService = c;
                } else if ("assignment".equals(c.bookingType()) && busy == null) {
                    busy = c;
                }
            }
        }
        if (outOfService != null) {
            return new ResourceView(id, name, OUT_OF_SERVICE, "Out of service, " + range(outOfService.start(), outOfService.end(), zone));
        }
        if (busy != null) {
            return new ResourceView(id, name, BUSY, "Assigned to " + busy.loadReference() + ", " + range(busy.start(), busy.end(), zone));
        }
        return new ResourceView(id, name, AVAILABLE, null);
    }

    /** "Mar 2, 10:00–14:00 MST", or "Mar 2, 22:00 MST – Mar 3, 06:00 MST" across days (UX-06: zone always shown). */
    static String range(Instant start, Instant end, ZoneId zone) {
        ZonedDateTime from = start.atZone(zone);
        ZonedDateTime to = end.atZone(zone);
        if (from.toLocalDate().equals(to.toLocalDate()) && from.getOffset().equals(to.getOffset())) {
            return DAY_TIME.format(from) + "–" + TIME_ZONE.format(to);
        }
        return DAY_TIME_ZONE.format(from) + " – " + DAY_TIME_ZONE.format(to);
    }

    static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
