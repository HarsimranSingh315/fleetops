package ca.fleetops.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;

import ca.fleetops.dispatch.domain.BookingWindow;
import ca.fleetops.dispatch.domain.ShownTime;

/** #89 (UX-06): what a dispatcher sees is what they entered, with an explicit UTC offset. */
class ShownTimeTest {

    private static final ZoneId EDMONTON = ZoneId.of("America/Edmonton");
    private static final ZoneId TORONTO = ZoneId.of("America/Toronto");

    /**
     * Alberta adopted permanent Alberta Time (ABT), UTC-06:00, and stopped changing clocks from November 2026.
     * If this fails, this JDK's time-zone data predates the change (tz 2026b or later is needed): update the
     * JDK, or every Edmonton window is read an hour off.
     */
    @Test
    void UX06_albertaTimeIsUtcMinusSixAllYearAfterTheChange() {
        for (String instant : new String[] {"2026-12-16T17:00:00Z", "2027-01-15T17:00:00Z", "2027-03-03T17:00:00Z",
                "2027-07-15T17:00:00Z", "2027-11-15T17:00:00Z"}) {
            assertThat(ShownTime.offset(Instant.parse(instant), EDMONTON))
                    .as("America/Edmonton at %s (this JDK's time-zone data may predate Alberta Time)", instant)
                    .isEqualTo("-06:00");
        }
    }

    @Test
    void UX06_anEdmontonWindowEnteredAfterTheChangeIsShownAsEntered() {
        BookingWindow window = BookingWindow.ofLocal("2026-12-16T10:00", "2026-12-16T14:00", EDMONTON);
        assertThat(window.start()).isEqualTo(Instant.parse("2026-12-16T16:00:00Z"));
        assertThat(ShownTime.local(window.start(), EDMONTON)).isEqualTo("2026-12-16T10:00");
        assertThat(ShownTime.local(window.end(), EDMONTON)).isEqualTo("2026-12-16T14:00");
        assertThat(ShownTime.window(window.start(), window.end(), EDMONTON)).isEqualTo("Dec 16, 10:00–14:00 (UTC-06:00)");
    }

    @Test
    void UX06_windowsAcrossDaysAndClockChangesNameEveryOffset() {
        assertThat(ShownTime.window(Instant.parse("2026-12-17T04:00:00Z"), Instant.parse("2026-12-17T12:00:00Z"), EDMONTON))
                .isEqualTo("Dec 16, 22:00 – Dec 17, 06:00 (UTC-06:00)");
        // Toronto still changes clocks: 2027-11-07 01:30 EDT to 05:00 EST.
        assertThat(ShownTime.window(Instant.parse("2027-11-07T05:30:00Z"), Instant.parse("2027-11-07T10:00:00Z"), TORONTO))
                .isEqualTo("Nov 7, 01:30 (UTC-04:00) – Nov 7, 05:00 (UTC-05:00)");
        assertThat(ShownTime.offset(Instant.parse("2027-01-15T12:00:00Z"), ZoneId.of("UTC"))).isEqualTo("+00:00");
    }
}
