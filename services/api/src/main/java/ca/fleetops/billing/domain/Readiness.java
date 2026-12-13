package ca.fleetops.billing.domain;

import java.util.ArrayList;
import java.util.List;

/**
 * Whether a delivered load can be billed (FIN-02), as a list of checks with structured codes (WF-04 A1, #103;
 * customer rules A2, #115). Each check is met, a blocker, or unknown, with details where useful (which fields,
 * which document). A load is ready only when every check is met. The tax setup isn't held yet (and charges and
 * problems are unknown when a caller doesn't pass them), so that check stays unknown and no load is ready yet: a customer profile alone never makes a load ready.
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
        /** A4.2 (#147): a document the order's terms require is stored for the load; details: type, latest version. */
        REQUIRED_DOCUMENT_RECEIVED,
        /** A4.2 (#147): a document the order's terms require is not stored for the load; details: type. */
        REQUIRED_DOCUMENT_MISSING,
        /** No charge information was given (kept for callers that don't pass charges). */
        CHARGES_NOT_ENTERED,
        /** WF-04 A3b (#135): no approved line haul in the order terms' currency. */
        LINE_HAUL_MISSING,
        /** Charges waiting for a decision; details list the charge IDs. */
        CHARGES_PENDING,
        /** Charges in another currency than the order's terms; details list the charge IDs (CR-17). */
        CURRENCY_MISMATCH,
        /** Charges of a type that needs evidence, without it; details list the charge IDs (ADR-0023 §3). */
        CHARGE_EVIDENCE_MISSING,
        /** Every open charge is approved, in the right currency, with its evidence, and a line haul exists. */
        CHARGES_APPROVED,
        /** No problem information was given (kept for callers that don't pass problems). */
        PROBLEMS_NOT_TRACKED,
        /** WF-04 A4 (#142): open problems that hold billing; details list the problem IDs (FIN-02, K-16). */
        BILLING_HOLD,
        /** Open problems that don't hold billing; details list the problem IDs. Never blocks. */
        PROBLEMS_OPEN,
        /** No open problem holds billing. */
        NO_BILLING_HOLDS,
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

    /**
     * What readiness needs to know about a load's charges (A3b). Only proposed and approved charges count; rejected,
     * withdrawn and voided are left out by the caller. IDs are kept as text for the details.
     */
    public record ChargeFacts(boolean approvedLineHaul, List<String> pending, List<String> currencyMismatch,
            List<String> evidenceMissing) {
    }

    /** The load's open problems (A4): those that hold billing, and those that don't. IDs as text for the details. */
    public record ProblemFacts(List<String> holds, List<String> openWithoutHold) {
    }

    /**
     * The documents stored for the load (A4.2): latest version by type. Only files that passed the virus scan are
     * stored, for this organization and this load.
     */
    public record DocumentFacts(java.util.Map<String, Integer> latestVersionByType) {
    }

    /** Document types FleetOps can check without stored-document facts (others are reported as not verifiable). */
    private static final List<String> VERIFIABLE = List.of("pod");

    /** Document types a load can hold, so a requirement for one of them can be checked (#138). */
    private static final List<String> STORABLE = List.of("pod", "bol", "rate_confirmation", "lumper_receipt", "scale_ticket",
            "other_receipt");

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
        return of(podVersion, customer, null);
    }

    /**
     * The checks for one delivered load. {@code charges} is null when the caller has no charge information (then the
     * charge check stays unknown, as in A1/A2).
     */
    public static Result of(Integer podVersion, CustomerFacts customer, ChargeFacts charges) {
        return of(podVersion, customer, charges, null);
    }

    /**
     * The checks for one delivered load. {@code problems} is null when the caller has no problem information (then the
     * problem check stays unknown, as before A4).
     */
    public static Result of(Integer podVersion, CustomerFacts customer, ChargeFacts charges, ProblemFacts problems) {
        return of(podVersion, customer, charges, problems, null);
    }

    /**
     * The checks for one delivered load. {@code documents} is null when the caller has no stored-document facts (then
     * required documents other than the POD stay not verifiable, as before A4.2).
     */
    public static Result of(Integer podVersion, CustomerFacts customer, ChargeFacts charges, ProblemFacts problems,
            DocumentFacts documents) {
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
                    if (document.equals("pod")) {
                        continue; // checked above, always
                    }
                    if (documents == null || !STORABLE.contains(document)) {
                        if (!VERIFIABLE.contains(document)) {
                            checks.add(new Check(Code.REQUIRED_DOCUMENT_NOT_VERIFIABLE, State.UNKNOWN, List.of(document)));
                        }
                        continue;
                    }
                    Integer version = documents.latestVersionByType().get(document);
                    checks.add(version == null ? new Check(Code.REQUIRED_DOCUMENT_MISSING, State.BLOCKER, List.of(document))
                            : new Check(Code.REQUIRED_DOCUMENT_RECEIVED, State.MET, List.of(document, String.valueOf(version))));
                }
                if (!customer.fieldsDifferingFromProfile().isEmpty()) {
                    checks.add(new Check(Code.TERMS_DIFFER_FROM_PROFILE, State.INFO, List.copyOf(customer.fieldsDifferingFromProfile())));
                }
            }
        }
        if (charges == null) {
            checks.add(new Check(Code.CHARGES_NOT_ENTERED, State.UNKNOWN));
        } else {
            int before = checks.size();
            if (!charges.approvedLineHaul()) {
                checks.add(new Check(Code.LINE_HAUL_MISSING, State.BLOCKER));
            }
            if (!charges.pending().isEmpty()) {
                checks.add(new Check(Code.CHARGES_PENDING, State.BLOCKER, List.copyOf(charges.pending())));
            }
            if (!charges.currencyMismatch().isEmpty()) {
                checks.add(new Check(Code.CURRENCY_MISMATCH, State.BLOCKER, List.copyOf(charges.currencyMismatch())));
            }
            if (!charges.evidenceMissing().isEmpty()) {
                checks.add(new Check(Code.CHARGE_EVIDENCE_MISSING, State.BLOCKER, List.copyOf(charges.evidenceMissing())));
            }
            if (checks.size() == before) {
                checks.add(new Check(Code.CHARGES_APPROVED, State.MET));
            }
        }
        if (problems == null) {
            checks.add(new Check(Code.PROBLEMS_NOT_TRACKED, State.UNKNOWN));
        } else {
            checks.add(problems.holds().isEmpty() ? new Check(Code.NO_BILLING_HOLDS, State.MET)
                    : new Check(Code.BILLING_HOLD, State.BLOCKER, List.copyOf(problems.holds())));
            if (!problems.openWithoutHold().isEmpty()) {
                checks.add(new Check(Code.PROBLEMS_OPEN, State.INFO, List.copyOf(problems.openWithoutHold())));
            }
        }
        checks.add(new Check(Code.FINANCIAL_INFORMATION_INCOMPLETE, State.UNKNOWN));
        boolean ready = checks.stream().allMatch(c -> c.state() == State.MET || c.state() == State.INFO);
        return new Result(ready, List.copyOf(checks));
    }
}
