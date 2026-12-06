package ca.fleetops.dispatch.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.time.ZoneOffset;

/**
 * When a driver and a truck are reserved: a half-open window [start, end) (DSP-04, K-08). Dispatchers enter
 * local times in the organization's time zone (founder decision on #87); this turns them into instants.
 * <ul>
 *   <li>Times look like {@code 2027-03-02T10:00} (minutes; seconds are allowed but not needed).</li>
 *   <li>A local time that doesn't exist that day (clocks spring forward) is refused, so nobody books an
 *       hour that never happens. A time that happens twice (clocks fall back) uses the earlier one.</li>
 *   <li>The end is after the start, and the window is at most 14 days long (the database checks the same).</li>
 * </ul>
 */
public record BookingWindow(Instant start, Instant end, ZoneId zone) {

    public static final Duration LONGEST = Duration.ofDays(14);

    public BookingWindow {
        if (start == null || end == null || zone == null || !end.isAfter(start) || Duration.between(start, end).compareTo(LONGEST) > 0) {
            throw new InvalidAssignment(InvalidAssignment.Problem.WINDOW);
        }
    }

    /** Parses two local times in {@code zone}; throws {@link InvalidAssignment} naming the problem. */
    public static BookingWindow ofLocal(String start, String end, ZoneId zone) {
        return new BookingWindow(instant(start, zone), instant(end, zone), zone);
    }

    private static Instant instant(String value, ZoneId zone) {
        LocalDateTime local;
        try {
            local = LocalDateTime.parse(value == null ? "" : value.strip());
        } catch (DateTimeParseException e) {
            throw new InvalidAssignment(InvalidAssignment.Problem.WINDOW);
        }
        if (local.getYear() < 2000 || local.getYear() > 2100) {
            throw new InvalidAssignment(InvalidAssignment.Problem.WINDOW);
        }
        List<ZoneOffset> offsets = zone.getRules().getValidOffsets(local);
        if (offsets.isEmpty()) {
            throw new InvalidAssignment(InvalidAssignment.Problem.TIME_SKIPPED);
        }
        // Two offsets: the local time happens twice (fall back). The earlier instant is the first one.
        return ZonedDateTime.ofLocal(local, zone, offsets.get(0)).toInstant();
    }
}
