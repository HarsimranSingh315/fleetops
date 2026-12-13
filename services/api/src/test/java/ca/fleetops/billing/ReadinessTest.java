package ca.fleetops.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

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
                Code.BILLING_CUSTOMER_MISSING, Code.CUSTOMER_REQUIREMENTS_UNKNOWN, Code.CHARGES_NOT_ENTERED, Code.PROBLEMS_NOT_TRACKED,
                Code.FINANCIAL_INFORMATION_INCOMPLETE);
        assertThat(withPod.checks()).filteredOn(c -> c.state() == State.UNKNOWN).hasSize(4);
    }

    @Test
    void FIN02_anOpenProblemHoldingBillingBlocksAndOtherOpenProblemsOnlyInform() {
        Readiness.ChargeFacts charges = new Readiness.ChargeFacts(true, List.of(), List.of(), List.of());
        Readiness.Result held = Readiness.of(1, null, charges, new Readiness.ProblemFacts(List.of("p1"), List.of("p2")));
        assertThat(held.checks()).contains(new Readiness.Check(Code.BILLING_HOLD, State.BLOCKER, List.of("p1")),
                new Readiness.Check(Code.PROBLEMS_OPEN, State.INFO, List.of("p2")));
        assertThat(held.checks()).extracting(Readiness.Check::code).doesNotContain(Code.PROBLEMS_NOT_TRACKED, Code.NO_BILLING_HOLDS);
        Readiness.Result clear = Readiness.of(1, null, charges, new Readiness.ProblemFacts(List.of(), List.of()));
        assertThat(clear.checks()).contains(new Readiness.Check(Code.NO_BILLING_HOLDS, State.MET))
                .extracting(Readiness.Check::code).doesNotContain(Code.PROBLEMS_OPEN, Code.BILLING_HOLD);
    }

    @Test
    void DOC05_requiredDocumentsAreReceivedOrMissingWhenStoredDocumentsAreKnown() {
        Readiness.CustomerFacts customer = new Readiness.CustomerFacts(List.of(), 30, "CAD",
                List.of("pod", "bol", "rate_confirmation", "scale_ticket"));
        Readiness.Result result = Readiness.of(2, customer, null, null,
                new Readiness.DocumentFacts(java.util.Map.of("pod", 2, "bol", 1, "lumper_receipt", 3)));
        assertThat(result.checks()).contains(
                new Readiness.Check(Code.REQUIRED_DOCUMENT_RECEIVED, State.MET, List.of("bol", "1")),
                new Readiness.Check(Code.REQUIRED_DOCUMENT_MISSING, State.BLOCKER, List.of("rate_confirmation")),
                new Readiness.Check(Code.REQUIRED_DOCUMENT_MISSING, State.BLOCKER, List.of("scale_ticket")));
        // The POD is its own check; a document that isn't required (the lumper receipt) adds nothing.
        assertThat(result.checks()).extracting(Readiness.Check::details).doesNotContain(List.of("pod"), List.of("lumper_receipt", "3"));
        assertThat(result.checks()).extracting(Readiness.Check::code).doesNotContain(Code.REQUIRED_DOCUMENT_NOT_VERIFIABLE);
        assertThat(result.ready()).isFalse();
        // Without trustworthy order terms nothing about documents is assumed.
        Readiness.CustomerFacts review = new Readiness.CustomerFacts(List.of(), null, null, List.of(), true, List.of());
        assertThat(Readiness.of(2, review, null, null, new Readiness.DocumentFacts(java.util.Map.of())).checks())
                .extracting(Readiness.Check::code).contains(Code.ORDER_TERMS_REVIEW_REQUIRED)
                .doesNotContain(Code.REQUIRED_DOCUMENT_MISSING, Code.REQUIRED_DOCUMENT_RECEIVED);
    }

    @Test
    void FIN02_aMissingPodIsABlockerAlongsideTheUnknowns() {
        Readiness.Result withoutPod = Readiness.of(null);
        assertThat(withoutPod.ready()).isFalse();
        assertThat(withoutPod.checks()).contains(new Readiness.Check(Code.POD_MISSING, State.BLOCKER));
        assertThat(withoutPod.checks()).filteredOn(c -> c.state() != State.MET).hasSize(6);
    }

    @Test
    void FIN02_aCompleteCustomerProfileStillLeavesTheUnknownsSoNoLoadIsReady() {
        Readiness.Result result = Readiness.of(1, new Readiness.CustomerFacts(List.of(), 30, "CAD", List.of("pod")));
        assertThat(result.ready()).isFalse();
        assertThat(result.checks()).extracting(Readiness.Check::code).containsExactly(Code.DELIVERED, Code.POD_RECEIVED,
                Code.CHARGES_NOT_ENTERED, Code.PROBLEMS_NOT_TRACKED, Code.FINANCIAL_INFORMATION_INCOMPLETE);
        assertThat(result.checks()).filteredOn(c -> c.state() == State.BLOCKER).isEmpty();
    }

    @Test
    void FIN02_anIncompleteProfileListsWhatIsMissingAsSeparateBlockers() {
        Readiness.Result result = Readiness.of(1, new Readiness.CustomerFacts(List.of("billingEmail", "city"), null, null, List.of("pod")));
        assertThat(result.checks()).contains(
                new Readiness.Check(Code.BILLING_PROFILE_INCOMPLETE, State.BLOCKER, List.of("billingEmail", "city")),
                new Readiness.Check(Code.PAYMENT_TERMS_MISSING, State.BLOCKER),
                new Readiness.Check(Code.BILLING_CURRENCY_MISSING, State.BLOCKER));
        assertThat(result.checks()).extracting(Readiness.Check::code).doesNotContain(Code.CUSTOMER_REQUIREMENTS_UNKNOWN);
    }

    @Test
    void DOC05_documentTypesFleetOpsCannotStoreYetAreReportedAsNotVerifiable() {
        Readiness.Result result = Readiness.of(1, new Readiness.CustomerFacts(List.of(), 30, "USD", List.of("pod", "bol", "rate_confirmation")));
        assertThat(result.checks()).filteredOn(c -> c.code() == Code.REQUIRED_DOCUMENT_NOT_VERIFIABLE)
                .extracting(Readiness.Check::details).containsExactly(List.of("bol"), List.of("rate_confirmation"));
        assertThat(result.checks()).filteredOn(c -> c.code() == Code.REQUIRED_DOCUMENT_NOT_VERIFIABLE)
                .allMatch(c -> c.state() == State.UNKNOWN);
    }

    @Test
    void FIN02_withoutOrderTermsNothingAboutCurrencyTermsOrDocumentsIsAssumed() {
        Readiness.Result result = Readiness.of(1, new Readiness.CustomerFacts(List.of(), null, null, List.of(), true, List.of()));
        assertThat(result.ready()).isFalse();
        assertThat(result.checks()).contains(new Readiness.Check(Code.ORDER_TERMS_REVIEW_REQUIRED, State.BLOCKER));
        assertThat(result.checks()).extracting(Readiness.Check::code)
                .doesNotContain(Code.PAYMENT_TERMS_MISSING, Code.BILLING_CURRENCY_MISSING, Code.TERMS_DIFFER_FROM_PROFILE);
    }

    @Test
    void FIN02_aProfileDifferenceIsShownButNeverBlocks() {
        Readiness.Result result = Readiness.of(1, new Readiness.CustomerFacts(List.of(), 30, "CAD", List.of("pod"), false,
                List.of("billingCurrency")));
        assertThat(result.checks()).contains(new Readiness.Check(Code.TERMS_DIFFER_FROM_PROFILE, State.INFO, List.of("billingCurrency")));
        // Still not ready, but only because of the unknowns (charges, problems, tax), not the difference.
        assertThat(result.checks()).filteredOn(c -> c.state() == State.BLOCKER).isEmpty();
        assertThat(result.checks()).filteredOn(c -> c.state() == State.UNKNOWN).extracting(Readiness.Check::code)
                .containsExactly(Code.CHARGES_NOT_ENTERED, Code.PROBLEMS_NOT_TRACKED, Code.FINANCIAL_INFORMATION_INCOMPLETE);
    }

    @Test
    void FIN02_chargeBlockersAreSeparateAndListTheChargesAndOnlyAllClearIsMet() {
        Readiness.CustomerFacts terms = new Readiness.CustomerFacts(List.of(), 30, "CAD", List.of("pod"));
        Readiness.Result blocked = Readiness.of(1, terms, new Readiness.ChargeFacts(false, List.of("c1"), List.of("c2"), List.of("c3")));
        assertThat(blocked.checks()).contains(
                new Readiness.Check(Code.LINE_HAUL_MISSING, State.BLOCKER),
                new Readiness.Check(Code.CHARGES_PENDING, State.BLOCKER, List.of("c1")),
                new Readiness.Check(Code.CURRENCY_MISMATCH, State.BLOCKER, List.of("c2")),
                new Readiness.Check(Code.CHARGE_EVIDENCE_MISSING, State.BLOCKER, List.of("c3")));
        assertThat(blocked.checks()).extracting(Readiness.Check::code).doesNotContain(Code.CHARGES_APPROVED, Code.CHARGES_NOT_ENTERED);

        Readiness.Result clear = Readiness.of(1, terms, new Readiness.ChargeFacts(true, List.of(), List.of(), List.of()));
        assertThat(clear.checks()).contains(new Readiness.Check(Code.CHARGES_APPROVED, State.MET));
        // Still never ready while problems and tax are unknown.
        assertThat(clear.ready()).isFalse();
    }
}
