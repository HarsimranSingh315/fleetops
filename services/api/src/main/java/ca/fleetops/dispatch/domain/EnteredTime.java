package ca.fleetops.dispatch.domain;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * A time an office user entered for something that happened (WF-03 stop events): a local time like
 * {@code 2026-12-10T08:15} in the organization's zone. Same rules as assignment windows (#87, #89): a time
 * skipped by a spring clock change is refused, a repeated fall-back time is its first occurrence.
 */
public final class EnteredTime {

    private EnteredTime() {
    }

    public static Instant parse(String value, ZoneId zone) {
        LocalDateTime local;
        try {
            local = LocalDateTime.parse(value == null ? "" : value.strip());
        } catch (DateTimeParseException e) {
            throw new InvalidEvent(InvalidEvent.Problem.TIME);
        }
        if (local.getYear() < 2000 || local.getYear() > 2100) {
            throw new InvalidEvent(InvalidEvent.Problem.TIME);
        }
        List<ZoneOffset> offsets = zone.getRules().getValidOffsets(local);
        if (offsets.isEmpty()) {
            throw new InvalidEvent(InvalidEvent.Problem.TIME_SKIPPED);
        }
        return ZonedDateTime.ofLocal(local, zone, offsets.get(0)).toInstant();
    }
}
