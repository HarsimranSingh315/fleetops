package ca.fleetops.billing.domain;

import java.util.ArrayList;
import java.util.List;

/**
 * Whether a delivered load can be billed (FIN-02), as a list of checks with structured codes (WF-04 A1, #103;
 * customer rules A2, #115). Each check is met, a blocker, or unknown, with details where useful (which fields,
 * which document). A load is ready only when every check is met. Charges, problems and the tax setup aren't held
 * yet, so those checks stay unknown and no load is ready yet: a customer profile alone never makes a load ready.
 * Since A2.1 (#120) currency, payment terms and required documents come from the order's own commercial terms,
 * not the customer's live profile. Informational checks ({@link State#INFO}) never block.
 */
public final class Readiness {

    public enum State {
        MET, BLOCKER, UNKNOWN,
        /** Worth knowing, never blocks (e.g. the customer's profile changed after the order's terms were set). */
        INFO
    }

    /** Stable codes for the website to explain and, later, to offer the action that resolves them. */
    public enum Code {
        DELIVERED,
        POD_RECEIVED,
        POD_MISSING,
        /** The order has no billing customer (A2). */
        BILLING_CUSTOMER_MISSING,
        /** No customer, so its requirements aren't known (A1 code, kept while no customer is set). */
        CUSTOMER_REQUIREMENTS_UNKNOWN,
        /** The customer's billing email or address is incomplete; details list the fields. */
        BILLING_PROFILE_INCOMPLETE,
        PAYMENT_TERMS_MISSING,
        BILLING_CURRENCY_MISSING,
        /** The order has a customer but no commercial terms version yet (older order): someone must review it (A2.1). */
        ORDER_TERMS_REVIEW_REQUIRED,
        /** The customer's current profile differs from the order's terms; details list the fields. Not applied by itself. */
        TERMS_DIFFER_FROM_PROFILE,
        /** The customer requires a document type FleetOps can't store yet; details name it. */
        REQUIRED_DOCUMENT_NOT_VERIFIABLE,
        /** No charge lines yet (WF-04 A3, FIN-01). */
        CHARGES_NOT_ENTERED,
        /** No problem records yet (WF-04 A4, DSP-11). */
        PROBLEMS_NOT_TRACKED,
        /** The tax setup isn't held yet (FIN-03, A-14). */
        FINANCIAL_INFORMATION_INCOMPLETE
    }

    public record Check(Code code, State state, List<String> details) {

        public Check(Code code, State state) {
            this(code, state, List.of());
        }
    }

    public record Result(boolean ready, List<Check> checks) {
    }

    /**
     * What readiness needs to know about the customer paying for the order. {@code missingFields} are the
     * billing fields not filled in; {@code requiredDocuments} are the customer's document type codes.
     */
    public record CustomerFacts(List<String> missingFields, Integer paymentTermsDays, String billingCurrency,
            List<String> requiredDocuments, boolean termsReviewRequired, List<String> fieldsDifferingFromProfile) {

        /** Facts read straight from a profile (no order terms involved). */
        public CustomerFacts(List<String> missingFields, Integer paymentTermsDays, String billingCurrency, List<String> requiredDocuments) {
            this(missingFields, paymentTermsDays, billingCurrency, requiredDocuments, false, List.of());
        }
    }

    /** Document types FleetOps can check today (others are reported as not verifiable). */
    private static final List<String> VERIFIABLE = List.of("pod");

    private Readiness() {
    }

    /** The checks for one delivered load with no customer information (A1 behaviour). */
    public static Result of(Integer podVersion) {
        return of(podVersion, null);
    }

    /**
     * The checks for one delivered load. {@code podVersion} is null when no POD is stored; {@code customer} is
     * null when the order has no billing customer.
     */
    public static Result of(Integer podVersion, CustomerFacts customer) {
        List<Check> checks = new ArrayList<>();
        checks.add(new Check(Code.DELIVERED, State.MET));
        // A POD is always required (FIN-02, DOC-05), whatever the customer profile says.
        checks.add(podVersion == null ? new Check(Code.POD_MISSING, State.BLOCKER) : new Check(Code.POD_RECEIVED, State.MET));
        if (customer == null) {
            checks.add(new Check(Code.BILLING_CUSTOMER_MISSING, State.BLOCKER));
            checks.add(new Check(Code.CUSTOMER_REQUIREMENTS_UNKNOWN, State.UNKNOWN));
        } else {
            if (!customer.missingFields().isEmpty()) {
                checks.add(new Check(Code.BILLING_PROFILE_INCOMPLETE, State.BLOCKER, List.copyOf(customer.missingFields())));
            }
            if (customer.termsReviewRequired()) {
                // No trustworthy terms for this order: nothing about currency, terms or documents is assumed.
                checks.add(new Check(Code.ORDER_TERMS_REVIEW_REQUIRED, State.BLOCKER));
            } else {
                if (customer.paymentTermsDays() == null) {
                    checks.add(new Check(Code.PAYMENT_TERMS_MISSING, State.BLOCKER));
                }
                if (customer.billingCurrency() == null) {
                    checks.add(new Check(Code.BILLING_CURRENCY_MISSING, State.BLOCKER));
                }
                for (String document : customer.requiredDocuments()) {
                    if (!VERIFIABLE.contains(document)) {
                        checks.add(new Check(Code.REQUIRED_DOCUMENT_NOT_VERIFIABLE, State.UNKNOWN, List.of(document)));
                    }
                }
                if (!customer.fieldsDifferingFromProfile().isEmpty()) {
                    checks.add(new Check(Code.TERMS_DIFFER_FROM_PROFILE, State.INFO, List.copyOf(customer.fieldsDifferingFromProfile())));
                }
            }
        }
        checks.add(new Check(Code.CHARGES_NOT_ENTERED, State.UNKNOWN));
        checks.add(new Check(Code.PROBLEMS_NOT_TRACKED, State.UNKNOWN));
        checks.add(new Check(Code.FINANCIAL_INFORMATION_INCOMPLETE, State.UNKNOWN));
        boolean ready = checks.stream().allMatch(c -> c.state() == State.MET || c.state() == State.INFO);
        return new Result(ready, List.copyOf(checks));
    }
}
