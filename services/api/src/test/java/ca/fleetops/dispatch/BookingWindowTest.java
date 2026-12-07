package ca.fleetops.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;

import ca.fleetops.dispatch.domain.BookingWindow;
import ca.fleetops.dispatch.domain.InvalidAssignment;

/**
 * WF-02 (#87): local times in the organization's zone become a half-open window. America/Toronto is used for
 * the clock-change cases because it still changes its clocks (Alberta keeps one offset all year in current
 * time-zone data). Synthetic values only.
 */
class BookingWindowTest {

    private static final ZoneId TORONTO = ZoneId.of("America/Toronto");

    @Test
    void UX06_localTimesAreReadInTheOrganizationsTimeZone() {
        BookingWindow window = BookingWindow.ofLocal("2027-01-12T10:00", "2027-01-12T14:00", TORONTO);
        assertThat(window.start()).isEqualTo(Instant.parse("2027-01-12T15:00:00Z"));
        assertThat(window.end()).isEqualTo(Instant.parse("2027-01-12T19:00:00Z"));
    }

    @Test
    void UX06_aTimeSkippedByTheSpringClockChangeIsRefused() {
        // 2027-03-14: Toronto clocks jump from 02:00 to 03:00; 02:30 never happens.
        assertThatThrownBy(() -> BookingWindow.ofLocal("2027-03-14T02:30", "2027-03-14T06:00", TORONTO))
                .isInstanceOfSatisfying(InvalidAssignment.class,
                        e -> assertThat(e.problem()).isEqualTo(InvalidAssignment.Problem.TIME_SKIPPED));
    }

    @Test
    void UX06_aTimeRepeatedByTheFallClockChangeUsesTheFirstOne() {
        // 2027-11-07: Toronto clocks go back from 02:00 to 01:00; 01:30 happens twice. The first is EDT (-04:00).
        BookingWindow window = BookingWindow.ofLocal("2027-11-07T01:30", "2027-11-07T05:00", TORONTO);
        assertThat(window.start()).isEqualTo(Instant.parse("2027-11-07T05:30:00Z"));
        // The window spans the change: 01:30 EDT to 05:00 EST is four and a half hours.
        assertThat(window.end()).isEqualTo(Instant.parse("2027-11-07T10:00:00Z"));
    }

    @Test
    void DSP04_theEndMustBeAfterTheStartAndWithinFourteenDays() {
        for (String[] w : new String[][] {
                {"2027-01-12T10:00", "2027-01-12T10:00"},
                {"2027-01-12T10:00", "2027-01-12T09:00"},
                {"2027-01-12T10:00", "2027-01-26T10:01"},
                {"", "2027-01-12T10:00"},
                {"tomorrow", "2027-01-12T10:00"},
                {"1999-12-31T10:00", "1999-12-31T12:00"}}) {
            assertThatThrownBy(() -> BookingWindow.ofLocal(w[0], w[1], TORONTO)).as("%s to %s", w[0], w[1])
                    .isInstanceOfSatisfying(InvalidAssignment.class,
                            e -> assertThat(e.problem()).isEqualTo(InvalidAssignment.Problem.WINDOW));
        }
        assertThat(BookingWindow.ofLocal("2027-01-12T10:00", "2027-01-26T10:00", TORONTO).end())
                .isEqualTo(Instant.parse("2027-01-26T15:00:00Z"));
    }
}
