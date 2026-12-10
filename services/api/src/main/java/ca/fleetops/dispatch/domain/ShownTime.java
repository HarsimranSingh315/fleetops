package ca.fleetops.dispatch.domain;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * How FleetOps shows a time to a person (UX-06, #89): the local time in the organization's zone and its
 * explicit UTC offset, for example "May 4, 10:00–14:00 (UTC-06:00)". Java converted the entered time, so Java
 * also produces what is shown; the website only prints these strings and never converts time zones itself.
 * Abbreviations (MST, MDT, ABT, CST) are not used: runtimes disagree about them, and Alberta Time (ABT) is
 * UTC-06:00 all year since November 2026.
 */
public final class ShownTime {

    private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm", Locale.ROOT);
    private static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.ENGLISH);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH);

    private ShownTime() {
    }

    /** The local date and time in {@code zone}, like {@code 2026-12-16T10:00}. */
    public static String local(Instant instant, ZoneId zone) {
        return LOCAL.format(instant.atZone(zone));
    }

    /** The UTC offset in {@code zone} at that instant, like {@code -06:00} (and {@code +00:00}, never {@code Z}). */
    public static String offset(Instant instant, ZoneId zone) {
        ZoneOffset offset = instant.atZone(zone).getOffset();
        return offset.getTotalSeconds() == 0 ? "+00:00" : offset.getId();
    }

    /** One moment for people: "Dec 10, 08:15 (UTC-06:00)" (WF-03 stop events). */
    public static String at(Instant instant, ZoneId zone) {
        return DAY_TIME.format(instant.atZone(zone)) + " (UTC" + offset(instant, zone) + ")";
    }

    /**
     * A window for people: "May 4, 10:00–14:00 (UTC-06:00)" on one day; "Dec 16, 22:00 – Dec 17, 06:00 (UTC-06:00)"
     * across days; each end with its own offset when a clock change falls inside the window.
     */
    public static String window(Instant start, Instant end, ZoneId zone) {
        ZonedDateTime from = start.atZone(zone);
        ZonedDateTime to = end.atZone(zone);
        String fromOffset = "(UTC" + offset(start, zone) + ")";
        String toOffset = "(UTC" + offset(end, zone) + ")";
        if (!from.getOffset().equals(to.getOffset())) {
            return DAY_TIME.format(from) + " " + fromOffset + " – " + DAY_TIME.format(to) + " " + toOffset;
        }
        if (from.toLocalDate().equals(to.toLocalDate())) {
            return DAY_TIME.format(from) + "–" + TIME.format(to) + " " + toOffset;
        }
        return DAY_TIME.format(from) + " – " + DAY_TIME.format(to) + " " + toOffset;
    }
}
