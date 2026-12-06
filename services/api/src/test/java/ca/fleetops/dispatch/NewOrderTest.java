package ca.fleetops.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;

import ca.fleetops.dispatch.domain.InvalidOrder;
import ca.fleetops.dispatch.domain.NewOrder;
import ca.fleetops.dispatch.domain.StopType;

/** WF-01 (#81, ADR-0009): the order rules, without a database. Synthetic values only. */
class NewOrderTest {

    @Test
    void DSP02_aReferenceAndAPickupThenADeliveryMakeAnOrder() {
        NewOrder order = NewOrder.of("  SYN-1001 ", List.of("pickup", "delivery"), List.of(" Calgary yard", "Red Deer DC "));
        assertThat(order.reference()).isEqualTo("SYN-1001");
        assertThat(order.stops()).extracting(NewOrder.NewStop::type).containsExactly(StopType.PICKUP, StopType.DELIVERY);
        assertThat(order.stops()).extracting(NewOrder.NewStop::locationLabel).containsExactly("Calgary yard", "Red Deer DC");
    }

    @Test
    void DSP02_multiStopLoadsKeepTheirOrder() {
        NewOrder order = NewOrder.of("SYN-1002", List.of("pickup", "pickup", "delivery", "delivery"),
                List.of("A", "B", "C", "D"));
        assertThat(order.stops()).extracting(NewOrder.NewStop::locationLabel).containsExactly("A", "B", "C", "D");
    }

    @Test
    void DSP02_theReferenceMustBeOneToFortyPrintableCharacters() {
        for (String reference : Arrays.asList(null, "", "   ", "x".repeat(41), "SYN\u00071", "SYN\u00851")) {
            assertThatThrownBy(() -> NewOrder.of(reference, List.of("pickup", "delivery"), List.of("A", "B")))
                    .as("reference %s", reference)
                    .isInstanceOfSatisfying(InvalidOrder.class, e -> assertThat(e.problem()).isEqualTo(InvalidOrder.Problem.REFERENCE));
        }
        assertThat(NewOrder.of("x".repeat(40), List.of("pickup", "delivery"), List.of("A", "B")).reference()).hasSize(40);
    }

    @Test
    void DSP02_stopsMustStartWithAPickupAndEndWithADelivery() {
        List<List<String>> wrong = List.of(
                List.of("pickup"),
                List.of("delivery", "pickup"),
                List.of("pickup", "pickup"),
                List.of("delivery", "delivery"),
                List.of("pickup", "border", "delivery"),
                Collections.nCopies(21, "pickup"));
        for (List<String> types : wrong) {
            List<String> labels = Collections.nCopies(types.size(), "A");
            assertThatThrownBy(() -> NewOrder.of("SYN-1", types, labels)).as("stops %s", types)
                    .isInstanceOfSatisfying(InvalidOrder.class, e -> assertThat(e.problem()).isEqualTo(InvalidOrder.Problem.STOPS));
        }
        assertThatThrownBy(() -> NewOrder.of("SYN-1", null, null)).isInstanceOf(InvalidOrder.class);
        assertThatThrownBy(() -> NewOrder.of("SYN-1", Arrays.asList("pickup", null), List.of("A", "B"))).isInstanceOf(InvalidOrder.class);
    }

    @Test
    void DSP02_everyStopNeedsALocationOfOneToEightyCharacters() {
        for (String label : Arrays.asList(null, "", "  ", "x".repeat(81), "line\nbreak")) {
            assertThatThrownBy(() -> NewOrder.of("SYN-1", List.of("pickup", "delivery"), Arrays.asList("A", label)))
                    .as("label %s", label)
                    .isInstanceOfSatisfying(InvalidOrder.class, e -> assertThat(e.problem()).isEqualTo(InvalidOrder.Problem.LOCATION));
        }
    }
}
