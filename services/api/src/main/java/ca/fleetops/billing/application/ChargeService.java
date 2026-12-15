package ca.fleetops.billing.application;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import ca.fleetops.billing.domain.ChargeRules;
import ca.fleetops.billing.domain.ChargeEligibility;
import ca.fleetops.billing.domain.ChargeRules.Evidence;
import ca.fleetops.dispatch.application.LoadBoard;
import ca.fleetops.platform.authorization.CurrentPermissions;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.platform.tenancy.application.TenantContext;

/** Runs within IdempotentCommands. Lock order: load, order customer, then charge. */
@Service
public class ChargeService {
    public record Proposal(String type, String quantity, String unitAmount, String currency, Boolean taxable,
            String description, Evidence evidence, UUID revisesChargeId, Integer termsVersion,
            Integer expectedVersion, Boolean confirmDuplicate, String duplicateReason) {
    }

    /**
     * {@code selfApprovalReason}: only when approving one's own charge under the sole-approver exception (#121);
     * the approval is then flagged.
     */
    public record Decision(Integer expectedVersion, String reason, String explanation, String selfApprovalReason) {
    }

    /** A charge as read back. Money as strings with fixed decimals, so no client reads it as a float. */
    public record ChargeView(UUID id, UUID loadId, UUID orderId, int termsVersion, String type, String description, String quantity,
            String unitAmount, String amount, String currency, boolean taxable, UUID stopId, java.time.Instant periodStart,
            java.time.Instant periodEnd, String externalReference, UUID evidenceId, UUID revisesChargeId, UUID proposedBy,
            UUID changedBy, String status, int version, String reason, boolean selfApproved, String selfApprovalReason,
            java.time.Instant changedAt, List<String> permittedActions, boolean selfApproval) {

        /**
         * G-7: the same charge with the actions the signed-in person may take on it now ({@code update_charge},
         * {@code withdraw_charge}, {@code approve_charge}, {@code reject_charge}, {@code void_charge}), and whether
         * approving would be approving their own charge under the sole-approver exception (a reason is then required).
         */
        ChargeView withActions(List<String> actions, boolean self) {
            return new ChargeView(id, loadId, orderId, termsVersion, type, description, quantity, unitAmount, amount, currency,
                    taxable, stopId, periodStart, periodEnd, externalReference, evidenceId, revisesChargeId, proposedBy, changedBy,
                    status, version, reason, selfApproved, selfApprovalReason, changedAt, List.copyOf(actions), self);
        }
    }

    /** One entry of a charge's history: the version, its status, who and when. */
    public record HistoryEntry(int version, String status, UUID changedBy, java.time.Instant changedAt, boolean selfApproved) {
    }

    public record Detail(ChargeView charge, List<HistoryEntry> history) {
    }

    /** Per currency, never added across currencies (CR-17). Rejected, withdrawn and voided charges count nowhere. */
    public record Total(String currency, String approved, String proposed) {
    }

    public record LoadCharges(UUID loadId, List<ChargeView> items, List<Total> totals) {
    }

    /** The sole-approver exception of the selected organization. */
    public record Policy(boolean selfApprovalEnabled, UUID soleApprover, String reason, java.time.Instant changedAt,
            java.time.Instant suspendedAt, int eligibleApprovers, int version) {
    }

    public record Result(UUID id, int version, String status, BigDecimal amount, String currency) {
    }

    public enum Action {
        APPROVE("approved", ChargeEligibility.Action.APPROVE), REJECT("rejected", ChargeEligibility.Action.REJECT),
        VOID("voided", ChargeEligibility.Action.VOID), WITHDRAW("withdrawn", ChargeEligibility.Action.WITHDRAW);

        private final String target;
        private final ChargeEligibility.Action eligibility;

        Action(String target, ChargeEligibility.Action eligibility) {
            this.target = target;
            this.eligibility = eligibility;
        }
    }

    public static final class Conflict extends RuntimeException {
        private final List<UUID> matches;

        Conflict(String code, List<UUID> matches) {
            super(code);
            this.matches = matches;
        }

        Conflict(String code) {
            this(code, List.of());
        }

        public List<UUID> matches() {
            return matches;
        }
    }

    private record Terms(int version, String currency) {
    }

    private record Existing(int version, String status, UUID proposer, UUID editor, int termsVersion, String currency) {
        ChargeEligibility.Charge facts() {
            return new ChargeEligibility.Charge(status, proposer, editor, termsVersion, currency);
        }
    }

    private final JdbcTemplate jdbc;
    private final LoadBoard loads;
    private final CurrentPermissions permissions;
    private final org.springframework.transaction.support.TransactionTemplate transactions;
    private final ca.fleetops.documents.application.DocumentService documents;

    public ChargeService(JdbcTemplate jdbc, LoadBoard loads, CurrentPermissions permissions,
            org.springframework.transaction.support.TransactionTemplate transactions,
            ca.fleetops.documents.application.DocumentService documents) {
        this.documents = documents;
        this.jdbc = jdbc;
        this.loads = loads;
        this.permissions = permissions;
        this.transactions = transactions;
    }

    public void require(Permission permission) {
        if (!permissions.allow(permission)) {
            throw new BillingProblem(BillingProblem.Kind.NOT_ALLOWED);
        }
    }

    private UUID actor() {
        UUID user = TenantContext.current().user().orElseThrow().value();
        return jdbc.queryForList("SELECT id FROM fleetops.membership WHERE user_id = ? AND status = 'active'",
                UUID.class, user).stream().findFirst().orElseThrow(() -> new BillingProblem(BillingProblem.Kind.NOT_ALLOWED));
    }

    private UUID lockLoad(UUID load) {
        loads.lockedStatus(load).orElseThrow(ChargeService::missing);
        UUID order = loads.orderOf(load).orElseThrow(ChargeService::missing);
        jdbc.queryForList("SELECT customer_id FROM fleetops.order_customer WHERE order_id = ? FOR UPDATE", UUID.class, order);
        return order;
    }

    private static BillingProblem missing() {
        return new BillingProblem(BillingProblem.Kind.NOT_FOUND);
    }

    private void checkTerms(UUID order, Integer version, String currency) {
        Terms terms = jdbc.query("""
                SELECT version, billing_currency FROM fleetops.order_commercial_terms
                WHERE order_id = ? ORDER BY version DESC LIMIT 1
                """, (rs, n) -> new Terms(rs.getInt(1), rs.getString(2)), order)
                .stream().findFirst().orElse(null);
        String refused = ChargeEligibility.termsRefusal(terms == null ? null : new ChargeEligibility.Terms(terms.version(),
                terms.currency()), version, currency);
        if (refused != null) {
            throw new Conflict(refused);
        }
    }

    private Existing lockCharge(UUID load, UUID id, Integer expectedVersion) {
        Existing row = jdbc.query("""
                SELECT version, status, proposed_by, changed_by, terms_version, currency
                FROM fleetops.charge WHERE load_id = ? AND id = ? FOR UPDATE
                """, (rs, n) -> new Existing(rs.getInt(1), rs.getString(2), rs.getObject(3, UUID.class),
                        rs.getObject(4, UUID.class), rs.getInt(5), rs.getString(6)), load, id)
                .stream().findFirst().orElseThrow(ChargeService::missing);
        if (expectedVersion == null || row.version() != expectedVersion) {
            throw new Conflict("stale-version");
        }
        return row;
    }

    public Result propose(UUID load, UUID id, Proposal p) {
        require(Permission.CHARGES_PROPOSE);
        UUID order = lockLoad(load);
        UUID member = actor();
        if (id != null) {
            Existing previous = lockCharge(load, id, p.expectedVersion());
            String refused = ChargeEligibility.refusal(ChargeEligibility.Action.UPDATE, previous.facts(),
                    new ChargeEligibility.Actor(member, true, permissions.allow(Permission.CHARGES_APPROVE)), null, null, false);
            if (refused != null || p.revisesChargeId() != null) {
                throw new Conflict(refused == null ? "invalid-transition" : refused);
            }
        } else if (p.revisesChargeId() != null) {
            List<String> source = jdbc.queryForList("SELECT status FROM fleetops.charge WHERE load_id = ? AND id = ?",
                    String.class, load, p.revisesChargeId());
            if (source.isEmpty()) {
                throw missing();
            }
            if (!source.getFirst().equals("rejected")) {
                throw new Conflict("invalid-revision");
            }
        }
        Evidence evidence = p.evidence() == null ? new Evidence(null, null, null, null, null) : p.evidence();
        evidence.validate(p.type());
        requireFittingEvidence(load, p.type(), evidence.documentId());
        ChargeRules.Price price = ChargeRules.price(p.quantity(), p.unitAmount());
        if (p.taxable() == null || !("CAD".equals(p.currency()) || "USD".equals(p.currency()))
                || (p.description() != null && !validText(p.description()))
                || ("other".equals(p.type()) && (p.description() == null || evidence.documentId() == null))) {
            throw new ChargeRules.Invalid("invalid-charge");
        }
        checkTerms(order, p.termsVersion(), p.currency());
        List<UUID> matches = duplicates(load, id, p.type(), evidence);
        if (!matches.isEmpty() && (!Boolean.TRUE.equals(p.confirmDuplicate()) || !validText(p.duplicateReason()))) {
            throw new Conflict("possible-duplicate", matches);
        }
        String reason = matches.isEmpty() ? null : p.duplicateReason();
        try {
            UUID saved = id;
            if (id == null) {
                saved = jdbc.queryForObject("""
                        INSERT INTO fleetops.charge (organization_id, load_id, order_id, terms_version, charge_type,
                            quantity, unit_amount, currency, taxable, description, stop_id, period_start, period_end,
                            external_reference, evidence_id, revises_charge_id, proposed_by, changed_by, reason)
                        VALUES (fleetops.current_org_id(), ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                        """, UUID.class, load, order, p.termsVersion(), p.type(), price.quantity(), price.unit(),
                        p.currency(), p.taxable(), p.description(), evidence.stopId(), timestamp(evidence.start()),
                        timestamp(evidence.end()), evidence.reference(), evidence.documentId(), p.revisesChargeId(),
                        member, member, reason);
            } else {
                jdbc.update("""
                        UPDATE fleetops.charge SET terms_version = ?, charge_type = ?, quantity = ?, unit_amount = ?,
                            currency = ?, taxable = ?, description = ?, stop_id = ?, period_start = ?, period_end = ?,
                            external_reference = ?, evidence_id = ?, changed_by = ?, reason = ?, version = version + 1
                        WHERE load_id = ? AND id = ?
                        """, p.termsVersion(), p.type(), price.quantity(), price.unit(), p.currency(), p.taxable(),
                        p.description(), evidence.stopId(), timestamp(evidence.start()), timestamp(evidence.end()),
                        evidence.reference(), evidence.documentId(), member, reason, load, id);
            }
            return result(load, saved);
        } catch (DataIntegrityViolationException failure) {
            if (failure.getRootCause() instanceof java.sql.SQLException sql && "23503".equals(sql.getSQLState())) {
                throw missing();
            }
            throw failure;
        }
    }

    /**
     * A1/A3b.1: the evidence must be a stored document of this load (so of this organization, and clean: only files
     * that passed the virus scan get a row), of a type that fits the charge. A POD is never a lumper receipt.
     */
    private void requireFittingEvidence(UUID load, String type, UUID documentId) {
        if (documentId == null) {
            return;
        }
        String documentType = documents.storedDocuments(List.of(load)).getOrDefault(load, List.of()).stream()
                .filter(d -> d.documentId().equals(documentId)).map(ca.fleetops.documents.application.DocumentService.Stored::documentType)
                .findFirst().orElseThrow(ChargeService::missing);
        if (!ChargeEligibility.evidenceFits(type, documentType)) {
            throw new ChargeRules.Invalid("evidence-wrong-type");
        }
    }

    private static Timestamp timestamp(java.time.Instant value) {
        return value == null ? null : Timestamp.from(value);
    }

    private static boolean validText(String text) {
        return text != null && !text.isBlank() && text.length() <= 300;
    }

    private List<UUID> duplicates(UUID load, UUID excluded, String type, Evidence evidence) {
        return jdbc.query("""
                SELECT id, stop_id, period_start, period_end, external_reference, evidence_id FROM fleetops.charge
                WHERE load_id = ? AND charge_type = ? AND status IN ('proposed','approved') ORDER BY id
                """, (rs, n) -> {
                    UUID id = rs.getObject(1, UUID.class);
                    Timestamp start = rs.getTimestamp(3);
                    Timestamp end = rs.getTimestamp(4);
                    Evidence prior = new Evidence(rs.getObject(2, UUID.class), start == null ? null : start.toInstant(),
                            end == null ? null : end.toInstant(), rs.getString(5), rs.getObject(6, UUID.class));
                    return !id.equals(excluded) && evidence.matches(type, prior) ? id : null;
                }, load, type).stream().filter(java.util.Objects::nonNull).toList();
    }

    // ---- reads (A3a follow-up) --------------------------------------------------------------------

    private static final String VIEW_COLUMNS = """
            id, load_id, order_id, terms_version, charge_type, description, quantity, unit_amount, amount, currency, taxable,
            stop_id, period_start, period_end, external_reference, evidence_id, revises_charge_id, proposed_by, changed_by,
            status, version, reason, self_approved, self_approval_reason, changed_at""";

    private static ChargeView view(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new ChargeView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getInt(4),
                rs.getString(5), rs.getString(6), rs.getBigDecimal(7).setScale(3).toPlainString(),
                rs.getBigDecimal(8).setScale(2).toPlainString(), rs.getBigDecimal(9).setScale(2).toPlainString(), rs.getString(10),
                rs.getBoolean(11), rs.getObject(12, UUID.class), instant(rs.getTimestamp(13)), instant(rs.getTimestamp(14)),
                rs.getString(15), rs.getObject(16, UUID.class), rs.getObject(17, UUID.class), rs.getObject(18, UUID.class),
                rs.getObject(19, UUID.class), rs.getString(20), rs.getInt(21), rs.getString(22), rs.getBoolean(23), rs.getString(24),
                instant(rs.getTimestamp(25)), List.of(), false);
    }

    /** Who is reading, and the facts every charge of one order is judged against (two queries per request, not per charge). */
    private record Judge(ChargeEligibility.Actor actor, ChargeEligibility.Policy policy, ChargeEligibility.Terms terms) {

        /** The commands' own rule ({@link ChargeEligibility#refusal}), asked for every action on this charge. */
        ChargeView judge(ChargeView c) {
            ChargeEligibility.Charge facts = new ChargeEligibility.Charge(c.status(), c.proposedBy(), c.changedBy(), c.termsVersion(),
                    c.currency());
            List<String> allowed = java.util.Arrays.stream(ChargeEligibility.Action.values())
                    .filter(a -> ChargeEligibility.refusal(a, facts, actor, policy, terms, true) == null).map(a -> a.code).toList();
            return c.withActions(allowed, allowed.contains(ChargeEligibility.Action.APPROVE.code)
                    && ChargeEligibility.needsSelfApproval(facts, actor));
        }
    }

    private Judge judgeFor(UUID order) {
        return new Judge(new ChargeEligibility.Actor(actor(), permissions.allow(Permission.CHARGES_PROPOSE),
                permissions.allow(Permission.CHARGES_APPROVE)), eligibilityPolicy(false), currentTerms(order));
    }

    private static java.time.Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    /** A load's charges, oldest first, with totals per currency. */
    public LoadCharges list(UUID load) {
        return transactions.execute(tx -> listIn(load));
    }

    private LoadCharges listIn(UUID load) {
        require(Permission.CHARGES_PROPOSE);
        loads.orderOf(load).orElseThrow(ChargeService::missing);
        // Oldest proposal first: the first history entry's time, which no later decision changes.
        List<ChargeView> stored = jdbc.query("SELECT " + VIEW_COLUMNS + " FROM fleetops.charge c WHERE load_id = ? ORDER BY "
                + "(SELECT min(e.changed_at) FROM fleetops.charge_event e WHERE e.organization_id = c.organization_id AND e.charge_id = c.id), id",
                (rs, n) -> view(rs), load);
        Judge judge = stored.isEmpty() ? null : judgeFor(stored.getFirst().orderId());
        List<ChargeView> items = stored.stream().map(c -> judge.judge(c)).toList();
        java.util.Map<String, BigDecimal[]> sums = new java.util.TreeMap<>();
        for (ChargeView c : items) {
            BigDecimal[] sum = sums.computeIfAbsent(c.currency(), k -> new BigDecimal[] {BigDecimal.ZERO.setScale(2), BigDecimal.ZERO.setScale(2)});
            if (c.status().equals("approved")) {
                sum[0] = sum[0].add(new BigDecimal(c.amount()));
            } else if (c.status().equals("proposed")) {
                sum[1] = sum[1].add(new BigDecimal(c.amount()));
            }
        }
        List<Total> totals = sums.entrySet().stream()
                .map(e -> new Total(e.getKey(), e.getValue()[0].toPlainString(), e.getValue()[1].toPlainString())).toList();
        return new LoadCharges(load, items, totals);
    }

    /** One charge with its full history (from the trigger-written history table). */
    public Detail detail(UUID load, UUID id) {
        return transactions.execute(tx -> detailIn(load, id));
    }

    private Detail detailIn(UUID load, UUID id) {
        require(Permission.CHARGES_PROPOSE);
        ChargeView charge = jdbc.query("SELECT " + VIEW_COLUMNS + " FROM fleetops.charge WHERE load_id = ? AND id = ?",
                (rs, n) -> view(rs), load, id).stream().findFirst().orElseThrow(ChargeService::missing);
        charge = judgeFor(charge.orderId()).judge(charge);
        List<HistoryEntry> history = jdbc.query("""
                SELECT version, snapshot->>'status', changed_by, changed_at, coalesce((snapshot->>'self_approved')::boolean, false)
                FROM fleetops.charge_event WHERE charge_id = ? ORDER BY version
                """, (rs, n) -> new HistoryEntry(rs.getInt(1), rs.getString(2), rs.getObject(3, UUID.class),
                        rs.getTimestamp(4).toInstant(), rs.getBoolean(5)), id);
        return new Detail(charge, history);
    }

    // ---- the sole-approver exception (#121) ---------------------------------------------------------

    /** Reads the policy; never writes (a missing row means "off"). */
    public Policy policy() {
        return transactions.execute(tx -> {
            require(Permission.CHARGES_APPROVE);
            return readPolicy(false);
        });
    }

    /**
     * Turns the exception on (an owner, with a reason, only while they are the only member who can approve) or off.
     * A later change to who can approve suspends it until it is turned on again (database trigger).
     */
    /** Runs inside the idempotent command's transaction. */
    public Policy setPolicy(boolean enabled, String reason, Integer expectedVersion) {
        require(Permission.BILLING_POLICY);
        UUID member = actor();
        Policy current = readPolicy(true);
        if (expectedVersion == null || current.version() != expectedVersion) {
            throw new Conflict("stale-version");
        }
        String text = reason == null || reason.isBlank() ? null : reason.strip();
        if ((enabled && text == null) || (text != null && (text.length() > 200 || text.chars().anyMatch(Character::isISOControl)))) {
            throw new ChargeRules.Invalid("invalid-reason");
        }
        if (enabled) {
            List<UUID> approvers = eligibleApprovers();
            if (approvers.size() != 1 || !approvers.getFirst().equals(member)) {
                throw new Conflict("sole-approver-required");
            }
        }
        jdbc.update("""
                UPDATE fleetops.billing_policy SET self_approval_enabled = ?, sole_approver_membership = ?, changed_by_membership = ?,
                    change_reason = ?, changed_at = now(), suspended_at = NULL, version = version + 1
                WHERE organization_id = fleetops.current_org_id()
                """, enabled, enabled ? member : null, member, text);
        return readPolicy(false);
    }

    private Policy readPolicy(boolean lock) {
        if (lock) {
            jdbc.update("INSERT INTO fleetops.billing_policy (organization_id) VALUES (fleetops.current_org_id()) ON CONFLICT DO NOTHING");
        }
        Policy row = jdbc.query("SELECT self_approval_enabled, sole_approver_membership, change_reason, changed_at, suspended_at, version "
                + "FROM fleetops.billing_policy WHERE organization_id = fleetops.current_org_id()" + (lock ? " FOR UPDATE" : ""),
                (rs, n) -> new Policy(rs.getBoolean(1), rs.getObject(2, UUID.class), rs.getString(3), instant(rs.getTimestamp(4)),
                        instant(rs.getTimestamp(5)), 0, rs.getInt(6))).stream().findFirst()
                .orElse(new Policy(false, null, null, null, null, 0, 0));
        return new Policy(row.selfApprovalEnabled(), row.soleApprover(), row.reason(), row.changedAt(), row.suspendedAt(),
                eligibleApprovers().size(), row.version());
    }

    /** The order's current terms (with the order's customer row already locked by {@link #lockLoad}). */
    private ChargeEligibility.Terms currentTerms(UUID order) {
        return jdbc.query("""
                SELECT version, billing_currency FROM fleetops.order_commercial_terms
                WHERE order_id = ? ORDER BY version DESC LIMIT 1
                """, (rs, n) -> new ChargeEligibility.Terms(rs.getInt(1), rs.getString(2)), order).stream().findFirst().orElse(null);
    }

    /** The sole-approver policy as the eligibility rules need it. */
    public ChargeEligibility.Policy eligibilityPolicy(boolean lock) {
        Policy policy = readPolicy(lock);
        return new ChargeEligibility.Policy(policy.selfApprovalEnabled(), policy.soleApprover(), policy.eligibleApprovers());
    }

    /** The signed-in member of the selected organization, for readiness (inside the caller's transaction). */
    public UUID currentMember() {
        return actor();
    }

    /** Active members holding a role that may approve charges (the same list the database trigger uses). */
    private List<UUID> eligibleApprovers() {
        return jdbc.queryForList("""
                SELECT DISTINCT m.id FROM fleetops.membership m
                JOIN fleetops.membership_role r ON r.organization_id = m.organization_id AND r.membership_id = m.id
                WHERE m.status = 'active' AND r.role = ANY (fleetops.charge_approver_roles()) ORDER BY m.id
                """, UUID.class);
    }

    public Result decide(UUID load, UUID id, Decision decision, Action action) {
        require(action == Action.WITHDRAW ? Permission.CHARGES_PROPOSE : Permission.CHARGES_APPROVE);
        UUID order = lockLoad(load);
        UUID member = actor();
        Existing current = lockCharge(load, id, decision.expectedVersion());
        ChargeEligibility.Actor who = new ChargeEligibility.Actor(member, permissions.allow(Permission.CHARGES_PROPOSE),
                permissions.allow(Permission.CHARGES_APPROVE));
        boolean self = action == Action.APPROVE && ChargeEligibility.needsSelfApproval(current.facts(), who);
        String given = decision.selfApprovalReason();
        boolean reasonGiven = given != null && !given.isBlank();
        // The exception must be on, for this member, while they are the only possible approver. Read under a lock on
        // the policy row; the database re-checks it.
        ChargeEligibility.Policy policy = self && reasonGiven ? eligibilityPolicy(true) : new ChargeEligibility.Policy(false, null, 0);
        ChargeEligibility.Terms terms = action == Action.APPROVE ? currentTerms(order) : null;
        String refused = ChargeEligibility.refusal(action.eligibility, current.facts(), who, policy, terms, reasonGiven);
        if (ChargeEligibility.NOT_ALLOWED.equals(refused)) {
            throw new BillingProblem(BillingProblem.Kind.NOT_ALLOWED);
        }
        if (refused != null) {
            throw new Conflict(refused);
        }
        String selfReason = null;
        if (self) {
            selfReason = given.strip();
            if (selfReason.length() > 200 || selfReason.chars().anyMatch(Character::isISOControl)) {
                throw new ChargeRules.Invalid("invalid-reason");
            }
        }
        String reason = decision.reason();
        if (action == Action.REJECT) {
            if (reason == null || !Set.of("not_supported_by_evidence", "not_in_agreement", "wrong_amount",
                    "duplicate", "other").contains(reason)) {
                throw new ChargeRules.Invalid("invalid-reason");
            }
            if ("other".equals(reason)) {
                if (!validText(decision.explanation())) {
                    throw new ChargeRules.Invalid("invalid-reason");
                }
                reason = "other: " + decision.explanation();
            }
        }
        if ((action == Action.VOID || reason != null) && !validText(reason)) {
            throw new ChargeRules.Invalid("invalid-reason");
        }
        if (selfReason != null) {
            jdbc.update("""
                    UPDATE fleetops.charge SET status = ?, changed_by = ?, reason = ?, self_approved = true, self_approval_reason = ?,
                        version = version + 1
                    WHERE load_id = ? AND id = ?
                    """, action.target, member, reason, selfReason, load, id);
            return result(load, id);
        }
        jdbc.update("""
                UPDATE fleetops.charge SET status = ?, changed_by = ?, reason = ?, version = version + 1
                WHERE load_id = ? AND id = ?
                """, action.target, member, reason, load, id);
        return result(load, id);
    }

    private Result result(UUID load, UUID id) {
        return jdbc.queryForObject("""
                SELECT version, status, amount, currency FROM fleetops.charge WHERE load_id = ? AND id = ?
                """, (rs, n) -> new Result(id, rs.getInt(1), rs.getString(2), rs.getBigDecimal(3), rs.getString(4)), load, id);
    }
}
