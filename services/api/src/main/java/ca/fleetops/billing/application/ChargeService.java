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

    public record Decision(Integer expectedVersion, String reason, String explanation) {
    }

    public record Result(UUID id, int version, String status, BigDecimal amount, String currency) {
    }

    public enum Action {
        APPROVE("approved"), REJECT("rejected"), VOID("voided"), WITHDRAW("withdrawn");

        private final String target;

        Action(String target) {
            this.target = target;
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
    }

    private final JdbcTemplate jdbc;
    private final LoadBoard loads;
    private final CurrentPermissions permissions;

    public ChargeService(JdbcTemplate jdbc, LoadBoard loads, CurrentPermissions permissions) {
        this.jdbc = jdbc;
        this.loads = loads;
        this.permissions = permissions;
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
                .stream().findFirst().orElseThrow(() -> new Conflict("terms-required"));
        if (version == null || terms.version() != version) {
            throw new Conflict("stale-terms");
        }
        if (!currency.equals(terms.currency())) {
            throw new Conflict("currency-mismatch");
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
            if (!previous.status().equals("proposed") || p.revisesChargeId() != null) {
                throw new Conflict("invalid-transition");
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

    public Result decide(UUID load, UUID id, Decision decision, Action action) {
        require(action == Action.WITHDRAW ? Permission.CHARGES_PROPOSE : Permission.CHARGES_APPROVE);
        UUID order = lockLoad(load);
        UUID member = actor();
        Existing current = lockCharge(load, id, decision.expectedVersion());
        if (!current.status().equals(action == Action.VOID ? "approved" : "proposed")) {
            throw new Conflict("invalid-transition");
        }
        if (action == Action.APPROVE) {
            if (member.equals(current.proposer()) || member.equals(current.editor())) {
                throw new Conflict("independent-approval-required");
            }
            checkTerms(order, current.termsVersion(), current.currency());
        }
        if (action == Action.WITHDRAW && !member.equals(current.proposer())) {
            throw new BillingProblem(BillingProblem.Kind.NOT_ALLOWED);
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
