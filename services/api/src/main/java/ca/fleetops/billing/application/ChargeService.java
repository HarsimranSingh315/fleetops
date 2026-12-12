package ca.fleetops.billing.application;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.billing.domain.ChargeAmount;
import ca.fleetops.dispatch.application.LoadBoard;
import ca.fleetops.platform.authorization.CurrentPermissions;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.platform.tenancy.application.TenantContext;

/**
 * Charge lines on a load (WF-04 A3a, #122; ADR-0023 with the #121 refinements; FIN-01, FIN-04). Propose, change while
 * proposed, approve, reject, void. Exact decimals ({@link ChargeAmount}), explicit currency checked against the order's
 * commercial terms (ADR-0024) before approval, version checks on every change, a row lock on every decision, possible
 * duplicates reviewed by a person, and nobody approving their own charge except through the audited sole-approver
 * exception. History and audit are written by the database. Charges don't change readiness yet (A3b).
 */
@Service
public class ChargeService {

    public static final Set<String> TYPES = Set.of("line_haul", "fuel_surcharge", "detention", "layover", "lumper", "extra_stop",
            "tonu", "tolls", "driver_assistance", "redelivery", "other");
    /** Types tied to a stop: two open ones at the same stop look like the same charge. */
    private static final Set<String> STOP_TYPES = Set.of("detention", "layover", "lumper", "extra_stop");
    /** Types a load normally has once. */
    private static final Set<String> ONCE_TYPES = Set.of("line_haul", "fuel_surcharge", "tonu");
    public static final Set<String> REJECT_REASONS = Set.of("not_supported_by_evidence", "not_in_agreement", "wrong_amount", "duplicate", "other");
    public static final Set<String> VOID_REASONS = Set.of("entry_error", "duplicate", "customer_disputed", "other");

    /** A charge as entered. Money comes as exact decimals; trailing zeros don't matter. */
    public record Draft(String type, String description, UUID stopId, Instant periodStart, Instant periodEnd, BigDecimal quantity,
            BigDecimal unitAmount, String currency, Boolean taxable, String externalReference, String evidenceNote, UUID revisesChargeId,
            boolean confirmDuplicate, String duplicateReason) {
    }

    /** One field that needs fixing; {@code code} is a fixed word. */
    public record FieldError(String field, String code) {
    }

    public static class InvalidCharge extends RuntimeException {
        private final List<FieldError> errors;

        public InvalidCharge(List<FieldError> errors) {
            super("Invalid charge");
            this.errors = List.copyOf(errors);
        }

        public List<FieldError> errors() {
            return errors;
        }
    }

    /** An open or approved charge that looks like the same one, and why. */
    public record Match(UUID chargeId, String type, String status, String amount, String currency, String reason) {
    }

    public static class PossibleDuplicate extends RuntimeException {
        private final List<Match> matches;

        public PossibleDuplicate(List<Match> matches) {
            super("Possible duplicate charge");
            this.matches = List.copyOf(matches);
        }

        public List<Match> matches() {
            return matches;
        }
    }

    /** Amounts are strings with exactly 2 (money) or 3 (quantity) decimal places, so no client reads them as floats. */
    public record ChargeView(UUID chargeId, UUID loadId, String type, String description, UUID stopId, Instant periodStart, Instant periodEnd,
            String externalReference, String evidenceNote, String quantity, String unitAmount, String amount, String currency, boolean taxable,
            String status, UUID revisesChargeId, boolean duplicateConfirmed, String duplicateReason, UUID proposedBy, Instant proposedAt,
            UUID decidedBy, Instant decidedAt, String decisionReason, String decisionText, Integer approvedTermsVersion, boolean selfApproved,
            String selfApprovalReason, UUID voidedBy, Instant voidedAt, String voidReason, String voidText, int version) {
    }

    public record HistoryEntry(int version, String action, UUID by, Instant at) {
    }

    public record ChargeDetail(ChargeView charge, List<HistoryEntry> history) {
    }

    /** Per currency, never added across currencies (CR-17). Rejected and voided charges count nowhere. */
    public record Total(String currency, String approved, String proposed) {
    }

    public record LoadCharges(UUID loadId, List<ChargeView> items, List<Total> totals) {
    }

    public record Policy(boolean selfApprovalEnabled, UUID soleApprover, String reason, Instant changedAt, Instant suspendedAt,
            int eligibleApprovers, int version) {
    }

    private static final String COLUMNS = """
            id, load_id, charge_type, description, stop_id, period_start, period_end, external_reference, evidence_note, quantity,
            unit_amount, amount, currency, taxable, status, revises_charge_id, duplicate_confirmed, duplicate_reason, proposed_by_membership,
            proposed_at, decided_by_membership, decided_at, decision_reason, decision_text, approved_terms_version, self_approved,
            self_approval_reason, voided_by_membership, voided_at, void_reason, void_text, version""";

    private static final RowMapper<ChargeView> VIEW = (rs, n) -> view(rs);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final CurrentPermissions permissions;
    private final LoadBoard loads;
    private final OrderTermsService terms;

    public ChargeService(JdbcTemplate jdbc, TransactionTemplate transactions, CurrentPermissions permissions, LoadBoard loads,
            OrderTermsService terms) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.permissions = permissions;
        this.loads = loads;
        this.terms = terms;
    }

    public void requireMayPropose() {
        require(Permission.CHARGES_PROPOSE);
    }

    public void requireMayApprove() {
        require(Permission.CHARGES_APPROVE);
    }

    public void requireMaySetPolicy() {
        require(Permission.BILLING_POLICY);
    }

    // ---- reads -----------------------------------------------------------------------------------

    public LoadCharges list(UUID loadId) {
        return transactions.execute(tx -> {
            requireMayPropose();
            if (loads.orderOf(loadId).isEmpty()) {
                throw new BillingProblem(BillingProblem.Kind.NOT_FOUND);
            }
            List<ChargeView> items = jdbc.query("SELECT " + COLUMNS + " FROM fleetops.charge WHERE load_id = ? ORDER BY proposed_at, id",
                    VIEW, loadId);
            Map<String, BigDecimal[]> sums = new LinkedHashMap<>();
            for (ChargeView c : items) {
                BigDecimal[] s = sums.computeIfAbsent(c.currency(), k -> new BigDecimal[] {BigDecimal.ZERO.setScale(2), BigDecimal.ZERO.setScale(2)});
                if (c.status().equals("approved")) {
                    s[0] = s[0].add(new BigDecimal(c.amount()));
                } else if (c.status().equals("proposed")) {
                    s[1] = s[1].add(new BigDecimal(c.amount()));
                }
            }
            List<Total> totals = sums.entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .map(e -> new Total(e.getKey(), e.getValue()[0].toPlainString(), e.getValue()[1].toPlainString())).toList();
            return new LoadCharges(loadId, items, totals);
        });
    }

    public ChargeDetail get(UUID chargeId) {
        return transactions.execute(tx -> {
            requireMayPropose();
            ChargeView charge = find(chargeId, false);
            List<HistoryEntry> history = jdbc.query("SELECT charge_version, action, by_membership, occurred_at FROM fleetops.charge_event "
                    + "WHERE charge_id = ? ORDER BY charge_version", (rs, n) -> new HistoryEntry(rs.getInt(1), rs.getString(2),
                            rs.getObject(3, UUID.class), rs.getTimestamp(4).toInstant()), chargeId);
            return new ChargeDetail(charge, history);
        });
    }

    // ---- commands --------------------------------------------------------------------------------

    public ChargeView propose(UUID loadId, Draft draft) {
        return transactions.execute(tx -> {
            requireMayPropose();
            UUID membership = membership();
            UUID order = loads.orderOf(loadId).orElseThrow(() -> new BillingProblem(BillingProblem.Kind.NOT_FOUND));
            ChargeAmount.Result money = validate(loadId, draft);
            requireCurrencyFitsTerms(order, draft.currency());
            if (draft.revisesChargeId() != null) {
                List<ChargeView> revised = jdbc.query("SELECT " + COLUMNS + " FROM fleetops.charge WHERE id = ? FOR UPDATE", VIEW,
                        draft.revisesChargeId());
                if (revised.isEmpty() || !revised.get(0).loadId().equals(loadId) || !revised.get(0).status().equals("rejected")) {
                    throw new BillingProblem(BillingProblem.Kind.CHARGE_NOT_REVISABLE);
                }
            }
            reviewDuplicates(loadId, draft, null);
            UUID id = UUID.randomUUID();
            try {
                jdbc.update("""
                        INSERT INTO fleetops.charge (id, organization_id, load_id, charge_type, description, stop_id, period_start, period_end,
                            external_reference, evidence_note, quantity, unit_amount, amount, currency, taxable, revises_charge_id,
                            duplicate_confirmed, duplicate_reason, proposed_by_membership, updated_by_membership)
                        VALUES (?, fleetops.current_org_id(), ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                        id, loadId, draft.type(), clean(draft.description()), draft.stopId(), ts(draft.periodStart()), ts(draft.periodEnd()),
                        clean(draft.externalReference()), clean(draft.evidenceNote()), money.quantity(), money.unitAmount(), money.amount(),
                        draft.currency(), draft.taxable(), draft.revisesChargeId(), confirmed(draft), confirmed(draft) ? clean(draft.duplicateReason()) : null,
                        membership, membership);
            } catch (DuplicateKeyException e) {
                throw new BillingProblem(BillingProblem.Kind.CHARGE_ALREADY_REVISED);
            }
            return find(id, false);
        });
    }

    /** Changes a proposed charge if it's still at {@code expectedVersion}. Its load and revision link stay. */
    public ChargeView update(UUID chargeId, Draft draft, int expectedVersion) {
        return transactions.execute(tx -> {
            requireMayPropose();
            UUID membership = membership();
            ChargeView current = lockedAt(chargeId, expectedVersion);
            if (!current.status().equals("proposed")) {
                throw new BillingProblem(BillingProblem.Kind.CHARGE_NOT_PROPOSED);
            }
            ChargeAmount.Result money = validate(current.loadId(), draft);
            requireCurrencyFitsTerms(loads.orderOf(current.loadId()).orElseThrow(), draft.currency());
            reviewDuplicates(current.loadId(), draft, chargeId);
            jdbc.update("""
                    UPDATE fleetops.charge SET charge_type = ?, description = ?, stop_id = ?, period_start = ?, period_end = ?,
                        external_reference = ?, evidence_note = ?, quantity = ?, unit_amount = ?, amount = ?, currency = ?, taxable = ?,
                        duplicate_confirmed = ?, duplicate_reason = ?, updated_by_membership = ?, updated_at = now(), version = version + 1
                    WHERE id = ?""",
                    draft.type(), clean(draft.description()), draft.stopId(), ts(draft.periodStart()), ts(draft.periodEnd()),
                    clean(draft.externalReference()), clean(draft.evidenceNote()), money.quantity(), money.unitAmount(), money.amount(),
                    draft.currency(), draft.taxable(), confirmed(draft), confirmed(draft) ? clean(draft.duplicateReason()) : null, membership, chargeId);
            return find(chargeId, false);
        });
    }

    /**
     * Approves a proposed charge. The order must have commercial terms in the charge's currency (checked now, against
     * the current terms version, which is recorded). The proposer can't approve unless the sole-approver exception is on,
     * they are still the only member who can approve, and they give a reason; such an approval is flagged.
     */
    public ChargeView approve(UUID chargeId, int expectedVersion, String selfApprovalReason) {
        return transactions.execute(tx -> {
            requireMayApprove();
            UUID membership = membership();
            ChargeView current = lockedAt(chargeId, expectedVersion);
            if (!current.status().equals("proposed")) {
                throw new BillingProblem(BillingProblem.Kind.CHARGE_NOT_PROPOSED);
            }
            UUID order = loads.orderOf(current.loadId()).orElseThrow();
            OrderTermsService.TermsVersion t = currentTerms(order);
            if (t == null || t.billingCurrency() == null) {
                throw new BillingProblem(BillingProblem.Kind.ORDER_TERMS_REQUIRED);
            }
            if (!t.billingCurrency().equals(current.currency())) {
                throw new BillingProblem(BillingProblem.Kind.CURRENCY_MISMATCH);
            }
            boolean self = current.proposedBy().equals(membership);
            String reason = clean(selfApprovalReason);
            if (self) {
                requireSoleApproverException(membership, reason);
            }
            jdbc.update("""
                    UPDATE fleetops.charge SET status = 'approved', decided_by_membership = ?, decided_at = now(), approved_terms_version = ?,
                        self_approved = ?, self_approval_reason = ?, updated_by_membership = ?, updated_at = now(), version = version + 1
                    WHERE id = ?""", membership, t.version(), self, self ? reason : null, membership, chargeId);
            return find(chargeId, false);
        });
    }

    public ChargeView reject(UUID chargeId, int expectedVersion, String reason, String explanation) {
        return transactions.execute(tx -> {
            requireMayApprove();
            UUID membership = membership();
            ChargeView current = lockedAt(chargeId, expectedVersion);
            if (!current.status().equals("proposed")) {
                throw new BillingProblem(BillingProblem.Kind.CHARGE_NOT_PROPOSED);
            }
            String text = reasonText(REJECT_REASONS, reason, explanation);
            jdbc.update("""
                    UPDATE fleetops.charge SET status = 'rejected', decided_by_membership = ?, decided_at = now(), decision_reason = ?,
                        decision_text = ?, updated_by_membership = ?, updated_at = now(), version = version + 1 WHERE id = ?""",
                    membership, reason, text, membership, chargeId);
            return find(chargeId, false);
        });
    }

    /** Voids an approved charge (not yet invoiced: invoices come with WF-04 C), with a reason. */
    public ChargeView voidCharge(UUID chargeId, int expectedVersion, String reason, String explanation) {
        return transactions.execute(tx -> {
            requireMayApprove();
            UUID membership = membership();
            ChargeView current = lockedAt(chargeId, expectedVersion);
            if (!current.status().equals("approved")) {
                throw new BillingProblem(BillingProblem.Kind.CHARGE_NOT_APPROVED);
            }
            String text = reasonText(VOID_REASONS, reason, explanation);
            jdbc.update("""
                    UPDATE fleetops.charge SET status = 'voided', voided_by_membership = ?, voided_at = now(), void_reason = ?, void_text = ?,
                        updated_by_membership = ?, updated_at = now(), version = version + 1 WHERE id = ?""",
                    membership, reason, text, membership, chargeId);
            return find(chargeId, false);
        });
    }

    // ---- the sole-approver exception ---------------------------------------------------------------

    public Policy policy() {
        return transactions.execute(tx -> {
            requireMayApprove();
            return readPolicy(false);
        });
    }

    /**
     * Turns the exception on (owner, reason required, only while exactly one member can approve: the owner) or off.
     * Any later change to who can approve suspends it until it is turned on again (database trigger).
     */
    public Policy setPolicy(boolean enabled, String reason, int expectedVersion) {
        return transactions.execute(tx -> {
            requireMaySetPolicy();
            UUID membership = membership();
            Policy current = readPolicy(true);
            if (current.version() != expectedVersion) {
                throw new CustomerService.StaleVersion(current.version());
            }
            String text = clean(reason);
            if (text != null && (text.length() > 200 || text.matches(".*\\p{Cntrl}.*"))) {
                throw new BillingProblem(BillingProblem.Kind.INVALID_DECISION_REASON);
            }
            if (enabled) {
                if (text == null) {
                    throw new BillingProblem(BillingProblem.Kind.INVALID_DECISION_REASON);
                }
                if (eligibleApprovers().size() != 1 || !eligibleApprovers().get(0).equals(membership)) {
                    throw new BillingProblem(BillingProblem.Kind.SOLE_APPROVER_REQUIRED);
                }
            }
            jdbc.update("""
                    UPDATE fleetops.billing_policy SET self_approval_enabled = ?, sole_approver_membership = ?, changed_by_membership = ?,
                        change_reason = ?, changed_at = now(), suspended_at = NULL, version = version + 1
                    WHERE organization_id = fleetops.current_org_id()""",
                    enabled, enabled ? membership : null, membership, text);
            return readPolicy(false);
        });
    }

    private void requireSoleApproverException(UUID membership, String reason) {
        Policy policy = readPolicy(true); // locks the policy row: a concurrent role change waits for this approval
        List<UUID> approvers = eligibleApprovers();
        if (!policy.selfApprovalEnabled() || !membership.equals(policy.soleApprover()) || approvers.size() != 1
                || !approvers.get(0).equals(membership)) {
            throw new BillingProblem(BillingProblem.Kind.SELF_APPROVAL_NOT_ALLOWED);
        }
        if (reason == null || reason.length() > 200 || reason.matches(".*\\p{Cntrl}.*")) {
            throw new BillingProblem(BillingProblem.Kind.SELF_APPROVAL_REASON_REQUIRED);
        }
    }

    private Policy readPolicy(boolean lock) {
        if (lock) {
            // Writers make sure the row exists, then lock it. Readers never write.
            jdbc.update("INSERT INTO fleetops.billing_policy (organization_id) VALUES (fleetops.current_org_id()) ON CONFLICT DO NOTHING");
        }
        List<Policy> rows = jdbc.query("""
                SELECT self_approval_enabled, sole_approver_membership, change_reason, changed_at, suspended_at, version
                FROM fleetops.billing_policy WHERE organization_id = fleetops.current_org_id()""" + (lock ? " FOR UPDATE" : ""),
                (rs, n) -> new Policy(rs.getBoolean(1), rs.getObject(2, UUID.class), rs.getString(3), rs.getTimestamp(4).toInstant(),
                        instant(rs.getTimestamp(5)), 0, rs.getInt(6)));
        Policy row = rows.isEmpty() ? new Policy(false, null, null, null, null, 0, 0) : rows.get(0);
        return new Policy(row.selfApprovalEnabled(), row.soleApprover(), row.reason(), row.changedAt(), row.suspendedAt(),
                eligibleApprovers().size(), row.version());
    }

    /** Active members holding a role that may approve charges. */
    private List<UUID> eligibleApprovers() {
        return jdbc.queryForList("""
                SELECT DISTINCT m.id FROM fleetops.membership m
                JOIN fleetops.membership_role r ON r.organization_id = m.organization_id AND r.membership_id = m.id
                WHERE m.status = 'active' AND r.role = ANY (fleetops.charge_approver_roles()) ORDER BY m.id""", UUID.class);
    }

    // ---- internals -------------------------------------------------------------------------------

    private ChargeAmount.Result validate(UUID loadId, Draft d) {
        List<FieldError> errors = new ArrayList<>();
        if (d.type() == null || !TYPES.contains(d.type())) {
            errors.add(new FieldError("type", "not-allowed"));
        }
        String description = clean(d.description());
        if (description != null && (description.length() > 200 || description.matches(".*\\p{Cntrl}.*"))) {
            errors.add(new FieldError("description", "too-long-or-invalid"));
        }
        if ("other".equals(d.type()) && description == null) {
            errors.add(new FieldError("description", "required-for-other"));
        }
        if ((d.periodStart() == null) != (d.periodEnd() == null)
                || (d.periodStart() != null && !d.periodEnd().isAfter(d.periodStart()))) {
            errors.add(new FieldError("periodEnd", "must-be-after-start"));
        }
        if (d.stopId() != null && !loads.stopOfLoad(loadId, d.stopId())) {
            errors.add(new FieldError("stopId", "not-a-stop-of-this-load"));
        }
        String reference = clean(d.externalReference());
        if (reference != null && (reference.length() > 60 || reference.matches(".*\\p{Cntrl}.*"))) {
            errors.add(new FieldError("externalReference", "too-long-or-invalid"));
        }
        String evidence = clean(d.evidenceNote());
        if (evidence != null && (evidence.length() > 500 || evidence.matches(".*\\p{Cntrl}.*"))) {
            errors.add(new FieldError("evidenceNote", "too-long-or-invalid"));
        }
        if (d.currency() == null || !Set.of("CAD", "USD").contains(d.currency())) {
            errors.add(new FieldError("currency", "must-be-cad-or-usd"));
        }
        if (d.taxable() == null) {
            errors.add(new FieldError("taxable", "required"));
        }
        if (d.confirmDuplicate()) {
            String why = clean(d.duplicateReason());
            if (why == null || why.length() > 200 || why.matches(".*\\p{Cntrl}.*")) {
                errors.add(new FieldError("duplicateReason", "required-when-confirming"));
            }
        }
        ChargeAmount.Result money = null;
        try {
            money = ChargeAmount.of(d.quantity(), d.unitAmount());
        } catch (ChargeAmount.Invalid e) {
            errors.add(new FieldError(e.field(), e.code()));
        }
        if (!errors.isEmpty()) {
            throw new InvalidCharge(errors);
        }
        return money;
    }

    /** When the order has terms with a currency, a charge in another currency is refused at once (CR-17). */
    private void requireCurrencyFitsTerms(UUID order, String currency) {
        OrderTermsService.TermsVersion t = currentTerms(order);
        if (t != null && t.billingCurrency() != null && !t.billingCurrency().equals(currency)) {
            throw new BillingProblem(BillingProblem.Kind.CURRENCY_MISMATCH);
        }
    }

    private OrderTermsService.TermsVersion currentTerms(UUID order) {
        OrderTermsService.Facts facts = terms.factsOfOrders(List.of(order)).get(order);
        return facts == null ? null : facts.current();
    }

    /**
     * Possible duplicates: an open or approved charge on the same load, of the same type, at the same stop (stop types),
     * in an overlapping period, with the same external reference, or a second one of a type a load has once. The
     * amount alone never decides. Refused unless the person confirms with a reason.
     */
    private void reviewDuplicates(UUID loadId, Draft d, UUID self) {
        if (d.confirmDuplicate()) {
            return;
        }
        List<ChargeView> same = jdbc.query("SELECT " + COLUMNS + " FROM fleetops.charge WHERE load_id = ? AND charge_type = ? "
                + "AND status IN ('proposed', 'approved') AND (?::uuid IS NULL OR id <> ?::uuid)", VIEW, loadId, d.type(),
                self == null ? null : self.toString(), self == null ? null : self.toString());
        List<Match> matches = new ArrayList<>();
        String reference = clean(d.externalReference());
        for (ChargeView c : same) {
            String why = null;
            if (reference != null && c.externalReference() != null && reference.equalsIgnoreCase(c.externalReference())) {
                why = "same-reference";
            } else if (d.periodStart() != null && c.periodStart() != null && d.periodStart().isBefore(c.periodEnd())
                    && c.periodStart().isBefore(d.periodEnd())) {
                why = "overlapping-period";
            } else if (STOP_TYPES.contains(d.type()) && d.stopId() != null && d.stopId().equals(c.stopId())) {
                why = "same-stop";
            } else if (ONCE_TYPES.contains(d.type())) {
                why = "already-on-load";
            }
            if (why != null) {
                matches.add(new Match(c.chargeId(), c.type(), c.status(), c.amount(), c.currency(), why));
            }
        }
        if (!matches.isEmpty()) {
            throw new PossibleDuplicate(matches);
        }
    }

    private ChargeView lockedAt(UUID chargeId, int expectedVersion) {
        ChargeView current = find(chargeId, true);
        if (current.version() != expectedVersion) {
            throw new CustomerService.StaleVersion(current.version());
        }
        return current;
    }

    private ChargeView find(UUID chargeId, boolean lock) {
        List<ChargeView> found = jdbc.query("SELECT " + COLUMNS + " FROM fleetops.charge WHERE id = ?" + (lock ? " FOR UPDATE" : ""), VIEW, chargeId);
        if (found.isEmpty()) {
            throw new BillingProblem(BillingProblem.Kind.NOT_FOUND);
        }
        return found.get(0);
    }

    private static String reasonText(Set<String> allowed, String reason, String explanation) {
        String text = clean(explanation);
        if (reason == null || !allowed.contains(reason) || ("other".equals(reason) && text == null)
                || (text != null && (text.length() > 200 || text.matches(".*\\p{Cntrl}.*")))) {
            throw new BillingProblem(BillingProblem.Kind.INVALID_DECISION_REASON);
        }
        return text;
    }

    private static boolean confirmed(Draft d) {
        return d.confirmDuplicate();
    }

    private static String clean(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static Timestamp ts(Instant at) {
        return at == null ? null : Timestamp.from(at);
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    private void require(Permission permission) {
        if (TenantContext.current().organization().isEmpty()) {
            throw new BillingProblem(BillingProblem.Kind.ORGANIZATION_REQUIRED);
        }
        if (!permissions.allow(permission)) {
            throw new BillingProblem(BillingProblem.Kind.NOT_ALLOWED);
        }
    }

    private UUID membership() {
        UUID user = TenantContext.current().user().orElseThrow(() -> new BillingProblem(BillingProblem.Kind.NOT_ALLOWED)).value();
        List<UUID> found = jdbc.queryForList("SELECT id FROM fleetops.membership WHERE user_id = ? AND status = 'active'", UUID.class, user);
        if (found.size() != 1) {
            throw new BillingProblem(BillingProblem.Kind.NOT_ALLOWED);
        }
        return found.get(0);
    }

    private static ChargeView view(ResultSet rs) throws SQLException {
        Object terms = rs.getObject(25);
        return new ChargeView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                rs.getObject(5, UUID.class), instant(rs.getTimestamp(6)), instant(rs.getTimestamp(7)), rs.getString(8), rs.getString(9),
                rs.getBigDecimal(10).toPlainString(), rs.getBigDecimal(11).toPlainString(), rs.getBigDecimal(12).toPlainString(),
                rs.getString(13), rs.getBoolean(14), rs.getString(15), rs.getObject(16, UUID.class), rs.getBoolean(17), rs.getString(18),
                rs.getObject(19, UUID.class), rs.getTimestamp(20).toInstant(), rs.getObject(21, UUID.class), instant(rs.getTimestamp(22)),
                rs.getString(23), rs.getString(24), terms == null ? null : ((Number) terms).intValue(), rs.getBoolean(26), rs.getString(27),
                rs.getObject(28, UUID.class), instant(rs.getTimestamp(29)), rs.getString(30), rs.getString(31), rs.getInt(32));
    }
}
