package ca.fleetops.billing.domain;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The one place that says whether a person may take an action on a charge (A3b.1, #140; ADR-0023, #121). The commands
 * ({@code ChargeService}) and the readiness list ({@code BillingReadiness}) both ask this class, so what the list offers
 * and what the command accepts cannot drift apart. The version check is not here: each command compares the version
 * it is given with the stored one, and readiness returns the version to send.
 */
public final class ChargeEligibility {

    private ChargeEligibility() {
    }

    /** Actions on an existing charge, by the names the API shows. */
    public enum Action {
        UPDATE("update_charge"), WITHDRAW("withdraw_charge"), APPROVE("approve_charge"), REJECT("reject_charge"),
        VOID("void_charge");

        public final String code;

        Action(String code) {
            this.code = code;
        }
    }

    /** The charge as stored. {@code editor} is the member who saved the current version. */
    public record Charge(String status, UUID proposer, UUID editor, int termsVersion, String currency) {
    }

    /** Who is asking, with what they may do by role. */
    public record Actor(UUID member, boolean mayPropose, boolean mayApprove) {
    }

    /** The sole-approver exception as it stands now (#121). */
    public record Policy(boolean selfApprovalEnabled, UUID soleApprover, int eligibleApprovers) {
    }

    /** The order's current terms; {@code null} when the order has none. */
    public record Terms(int version, String currency) {
    }

    /** Status an action needs. */
    private static final Map<Action, String> FROM = Map.of(Action.UPDATE, "proposed", Action.WITHDRAW, "proposed",
            Action.APPROVE, "proposed", Action.REJECT, "proposed", Action.VOID, "approved");

    /** Codes for the refusals; the commands turn them into the same 403 / 409 answers as before. */
    public static final String NOT_ALLOWED = "not-allowed";

    /**
     * Why this person may not take this action now, or {@code null} when they may. Checks in the order the commands
     * check: role, state, approval separation and the sole-approver policy, ownership, then the order's terms.
     * {@code selfApprovalReasonGiven}: whether the approver gave a self-approval reason (readiness assumes yes and
     * flags it with {@link #needsSelfApproval}).
     */
    public static String refusal(Action action, Charge charge, Actor actor, Policy policy, Terms terms, boolean selfApprovalReasonGiven) {
        boolean byRole = switch (action) {
            case UPDATE, WITHDRAW -> actor.mayPropose();
            case APPROVE, REJECT, VOID -> actor.mayApprove();
        };
        if (!byRole) {
            return NOT_ALLOWED;
        }
        if (!FROM.get(action).equals(charge.status())) {
            return "invalid-transition";
        }
        if (action == Action.APPROVE) {
            if (needsSelfApproval(charge, actor)) {
                if (!selfApprovalReasonGiven) {
                    return "independent-approval-required";
                }
                if (!policy.selfApprovalEnabled() || !actor.member().equals(policy.soleApprover()) || policy.eligibleApprovers() != 1) {
                    return "self-approval-not-allowed";
                }
            }
            return termsRefusal(terms, charge.termsVersion(), charge.currency());
        }
        if (action == Action.WITHDRAW && !actor.member().equals(charge.proposer())) {
            return NOT_ALLOWED;
        }
        return null;
    }

    /** Whether approving would be approving one's own charge (it needs the sole-approver exception and a reason). */
    public static boolean needsSelfApproval(Charge charge, Actor actor) {
        return actor.member().equals(charge.proposer()) || actor.member().equals(charge.editor());
    }

    /** A charge can be approved only against the order's current terms and in their currency. */
    public static String termsRefusal(Terms terms, Integer chargeTermsVersion, String chargeCurrency) {
        if (terms == null) {
            return "terms-required";
        }
        if (chargeTermsVersion == null || terms.version() != chargeTermsVersion) {
            return "stale-terms";
        }
        if (!terms.currency().equals(chargeCurrency)) {
            return "currency-mismatch";
        }
        return null;
    }

    // ---- evidence (A3b.1) --------------------------------------------------------------------------

    /**
     * Charge types that need a document before billing, and the document types that count for each (ADR-0023 §3;
     * carrier validation pending, UX-01). A POD never counts as a receipt.
     */
    public static final Map<String, Set<String>> REQUIRED_EVIDENCE = Map.of(
            "lumper", Set.of("lumper_receipt"),
            "other", Set.of("other_receipt", "scale_ticket"));

    /** Whether a stored document of this type can be evidence for this charge type. */
    public static boolean evidenceFits(String chargeType, String documentType) {
        Set<String> needed = REQUIRED_EVIDENCE.get(chargeType);
        return needed == null || needed.contains(documentType);
    }
}
