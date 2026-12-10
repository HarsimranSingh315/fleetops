package ca.fleetops.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import ca.fleetops.dispatch.domain.StopProgress;
import ca.fleetops.dispatch.domain.StopProgress.Next;
import ca.fleetops.dispatch.domain.StopProgress.Stop;

/** WF-03 (#91; DSP-10): stops are visited in sequence; arrive, then depart, then the next stop. */
class StopProgressTest {

    @Test
    void DSP10_eventsFollowTheStopsInSequence() {
        assertThat(StopProgress.next(List.of(new Stop(1, false, false), new Stop(2, false, false)))).isEqualTo(new Next(1, "arrived"));
        assertThat(StopProgress.next(List.of(new Stop(1, true, false), new Stop(2, false, false)))).isEqualTo(new Next(1, "departed"));
        assertThat(StopProgress.next(List.of(new Stop(1, true, true), new Stop(2, false, false)))).isEqualTo(new Next(2, "arrived"));
        assertThat(StopProgress.next(List.of(new Stop(1, true, true), new Stop(2, true, false)))).isEqualTo(new Next(2, "departed"));
    }

    @Test
    void DSP10_nothingIsNextWhenEveryStopHasDeparted() {
        assertThat(StopProgress.next(List.of(new Stop(1, true, true), new Stop(2, true, true), new Stop(3, true, true)))).isNull();
    }
}
