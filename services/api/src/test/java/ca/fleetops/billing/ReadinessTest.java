package ca.fleetops.billing;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import ca.fleetops.billing.domain.Readiness;
import ca.fleetops.billing.domain.Readiness.Code;
import ca.fleetops.billing.domain.Readiness.State;

/** FIN-02 (WF-04 A1): readiness checks without a database. */
class ReadinessTest {

    @Test
    void FIN02_aLoadIsNeverReadyWhileAnythingIsUnknown() {
        Readiness.Result withPod = Readiness.of(2);
        assertThat(withPod.ready()).isFalse();
        assertThat(withPod.checks()).extracting(Readiness.Check::code).containsExactly(Code.DELIVERED, Code.POD_RECEIVED,
                Code.CUSTOMER_REQUIREMENTS_UNKNOWN, Code.CHARGES_NOT_ENTERED, Code.PROBLEMS_NOT_TRACKED,
                Code.FINANCIAL_INFORMATION_INCOMPLETE);
        assertThat(withPod.checks()).filteredOn(c -> c.state() == State.UNKNOWN).hasSize(4);
    }

    @Test
    void FIN02_aMissingPodIsABlockerAlongsideTheUnknowns() {
        Readiness.Result withoutPod = Readiness.of(null);
        assertThat(withoutPod.ready()).isFalse();
        assertThat(withoutPod.checks()).contains(new Readiness.Check(Code.POD_MISSING, State.BLOCKER));
        assertThat(withoutPod.checks()).filteredOn(c -> c.state() != State.MET).hasSize(5);
    }
}
