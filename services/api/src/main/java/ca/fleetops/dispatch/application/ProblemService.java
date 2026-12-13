package ca.fleetops.dispatch.application;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.documents.application.DocumentService;
import ca.fleetops.platform.authorization.CurrentPermissions;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.platform.tenancy.application.TenantContext;

/**
 * Problems and disputes on a load, with an explicit billing impact (WF-04 A4, #142; DSP-11, FIN-02, K-16). A problem
 * opened with {@code billingImpact = hold} blocks invoicing until it is resolved, cancelled, or its hold is released
 * with a reason by someone allowed to override (FIN-02). Every version is kept as a snapshot and audited by database
 * triggers; the state machine is enforced in the database too (CR-15). Commands run inside the idempotent command's
 * transaction (CR-14) and check the caller's current permission there.
 */
@Service
public class ProblemService {

    /** Problem types (pending carrier validation, UX-01). Disputes are problems with a dispute type. */
    public static final Set<String> TYPES = Set.of("delay", "breakdown", "refused_freight", "damaged_freight", "shortage",
            "detention", "border_hold", "customer_dispute", "rate_dispute", "missing_document", "other");
    public static final Set<String> PRIORITIES = Set.of("critical", "high", "normal");
    public static final Set<String> IMPACTS = Set.of("hold", "none");

    /** Opening a problem. {@code billingImpact} must be chosen explicitly: hold or none. */
    public record Opening(String type, String priority, String billingImpact, UUID responsibleMembershipId, String summary,
            UUID evidenceDocumentId) {
    }

    /**
     * Changing an open problem: every editable field is sent as it should be. The billing impact can go from none to
     * hold here; going from hold to none is a release ({@link #releaseHold}).
     */
    public record Change(Integer expectedVersion, String priority, String billingImpact, UUID responsibleMembershipId,
            String summary, UUID evidenceDocumentId) {
    }

    /** Resolving (text = the resolution), cancelling or releasing a hold (text = the reason). */
    public record Closing(Integer expectedVersion, String text) {
    }

    public record ProblemView(UUID problemId, UUID loadId, String type, String priority, String billingImpact,
            UUID responsibleMembershipId, String summary, UUID evidenceDocumentId, String status, String resolution, String reason,
            UUID openedBy, Instant openedAt, UUID changedBy, Instant changedAt, Instant closedAt, int version, UUID holdSetBy) {
    }

    /** One version of a problem, as the history shows it. */
    public record HistoryEntry(int version, String status, String priority, String billingImpact, UUID responsibleMembershipId,
            String reason, String resolution, UUID changedBy, Instant changedAt) {
    }

    public record Detail(ProblemView problem, List<HistoryEntry> history) {
    }

    /**
     * A problem that matters to billing readiness: open, or closed but still holding billing until a financial release
     * (A4.1, #145).
     */
    public record OpenProblem(UUID problemId, UUID loadId, String type, String priority, String billingImpact,
            UUID responsibleMembershipId, String status, UUID holdSetBy, String summary, Instant openedAt, Instant holdSetAt) {
    }

    /**
     * The actions a person may take on one problem now (A4.1), by the same rules as the commands: resolve and cancel
     * need {@code problems.manage} and an open problem; release needs {@code billing.hold_release}, a hold, and someone
     * other than the person who set it.
     */
    public static List<String> permittedActions(OpenProblem p, UUID member, boolean mayManage, boolean mayRelease) {
        List<String> allowed = new java.util.ArrayList<>();
        if (mayManage && p.status().equals("open")) {
            allowed.add("resolve_problem");
            allowed.add("cancel_problem");
        }
        if (mayRelease && p.billingImpact().equals("hold") && !member.equals(p.holdSetBy())) {
            allowed.add("release_hold");
        }
        return List.copyOf(allowed);
    }

    /** A refusal with a fixed code; the controller advice turns it into RFC 9457 problem details. */
    public static final class Refusal extends RuntimeException {
        private final int status;

        public Refusal(int status, String code) {
            super(code);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    private static final String COLUMNS = "id, load_id, problem_type, priority, billing_impact, responsible_membership, summary, "
            + "evidence_id, status, resolution, reason, opened_by, opened_at, changed_by, changed_at, closed_at, version, hold_set_by";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final CurrentPermissions permissions;
    private final LoadBoard loads;
    private final DocumentService documents;

    public ProblemService(JdbcTemplate jdbc, TransactionTemplate transactions, CurrentPermissions permissions, LoadBoard loads,
            DocumentService documents) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.permissions = permissions;
        this.loads = loads;
        this.documents = documents;
    }

    /** The permission check against current roles, inside the command's transaction. */
    public void require(Permission permission) {
        if (TenantContext.current().organization().isEmpty()) {
            throw new Refusal(400, "organization-required");
        }
        if (!permissions.allow(permission)) {
            throw new Refusal(403, "not-allowed");
        }
    }

    // ---- commands (inside the idempotent command's transaction) ------------------------------------

    public ProblemView open(UUID load, Opening o) {
        require(Permission.PROBLEMS_MANAGE);
        UUID member = actor();
        lockLoad(load);
        if (o == null || o.type() == null || !TYPES.contains(o.type())) {
            throw new Refusal(400, "invalid-problem");
        }
        String summary = fields(o.priority(), o.billingImpact(), o.summary());
        requireResponsible(o.responsibleMembershipId());
        requireEvidence(load, o.evidenceDocumentId());
        UUID id = jdbc.queryForObject("""
                INSERT INTO fleetops.load_problem (organization_id, load_id, problem_type, priority, billing_impact,
                    responsible_membership, summary, evidence_id, opened_by, changed_by)
                VALUES (fleetops.current_org_id(), ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, load, o.type(), o.priority(), o.billingImpact(), o.responsibleMembershipId(), summary,
                o.evidenceDocumentId(), member, member);
        return view(load, id);
    }

    public ProblemView update(UUID load, UUID id, Change c) {
        require(Permission.PROBLEMS_MANAGE);
        UUID member = actor();
        lockLoad(load);
        ProblemView current = lockOpen(load, id, c == null ? null : c.expectedVersion());
        String summary = fields(c.priority(), c.billingImpact(), c.summary());
        if (current.billingImpact().equals("hold") && c.billingImpact().equals("none")) {
            throw new Refusal(409, "use-release-hold");
        }
        requireResponsible(c.responsibleMembershipId());
        requireEvidence(load, c.evidenceDocumentId());
        jdbc.update("""
                UPDATE fleetops.load_problem SET priority = ?, billing_impact = ?, responsible_membership = ?, summary = ?,
                    evidence_id = ?, reason = NULL, changed_by = ?, version = version + 1
                WHERE load_id = ? AND id = ?
                """, c.priority(), c.billingImpact(), c.responsibleMembershipId(), summary, c.evidenceDocumentId(), member, load, id);
        return view(load, id);
    }

    public ProblemView resolve(UUID load, UUID id, Closing c) {
        require(Permission.PROBLEMS_MANAGE);
        UUID member = actor();
        lockLoad(load);
        lockOpen(load, id, c == null ? null : c.expectedVersion());
        String resolution = text(c.text(), "invalid-resolution");
        jdbc.update("""
                UPDATE fleetops.load_problem SET status = 'resolved', resolution = ?, reason = NULL, changed_by = ?, version = version + 1
                WHERE load_id = ? AND id = ?
                """, resolution, member, load, id);
        return view(load, id);
    }

    public ProblemView cancel(UUID load, UUID id, Closing c) {
        require(Permission.PROBLEMS_MANAGE);
        UUID member = actor();
        lockLoad(load);
        lockOpen(load, id, c == null ? null : c.expectedVersion());
        String reason = text(c.text(), "invalid-reason");
        jdbc.update("""
                UPDATE fleetops.load_problem SET status = 'cancelled', reason = ?, changed_by = ?, version = version + 1
                WHERE load_id = ? AND id = ?
                """, reason, member, load, id);
        return view(load, id);
    }

    /**
     * The financial release (FIN-02; A4.1, #145): billing may go on. Needs {@code billing.hold_release} (owner, manager),
     * a reason, and someone other than the person who set the hold. Works on an open problem (which stays open) and on
     * a resolved or cancelled one (closing a problem never ends its hold). The database checks the same rules.
     */
    public ProblemView releaseHold(UUID load, UUID id, Closing c) {
        require(Permission.BILLING_HOLD_RELEASE);
        UUID member = actor();
        lockLoad(load);
        ProblemView current = lock(load, id, c == null ? null : c.expectedVersion());
        if (!current.billingImpact().equals("hold")) {
            throw new Refusal(409, "no-billing-hold");
        }
        if (member.equals(current.holdSetBy())) {
            throw new Refusal(409, "independent-release-required");
        }
        String reason = text(c.text(), "invalid-reason");
        jdbc.update("""
                UPDATE fleetops.load_problem SET billing_impact = 'none', reason = ?, changed_by = ?, version = version + 1
                WHERE load_id = ? AND id = ?
                """, reason, member, load, id);
        return view(load, id);
    }

    // ---- reads ----------------------------------------------------------------------------------------

    /** Every problem of a load, open ones first, newest first. */
    public List<ProblemView> list(UUID load) { // open first; closed problems still holding billing show their hold
        return transactions.execute(tx -> {
            require(Permission.LOADS_VIEW);
            if (loads.currentStatus(load).isEmpty()) {
                throw new Refusal(404, "not-found");
            }
            return jdbc.query("SELECT " + COLUMNS + " FROM fleetops.load_problem WHERE load_id = ? "
                    + "ORDER BY status = 'open' DESC, opened_at DESC, id", (rs, n) -> row(rs), load);
        });
    }

    /** One problem with every version (who changed what, when, and why). */
    public Detail detail(UUID load, UUID id) {
        return transactions.execute(tx -> {
            require(Permission.LOADS_VIEW);
            ProblemView problem = jdbc.query("SELECT " + COLUMNS + " FROM fleetops.load_problem WHERE load_id = ? AND id = ?",
                    (rs, n) -> row(rs), load, id).stream().findFirst().orElseThrow(() -> new Refusal(404, "not-found"));
            List<HistoryEntry> history = jdbc.query("""
                    SELECT version, snapshot->>'status', snapshot->>'priority', snapshot->>'billing_impact',
                           (snapshot->>'responsible_membership')::uuid, snapshot->>'reason', snapshot->>'resolution', changed_by, changed_at
                    FROM fleetops.load_problem_event WHERE problem_id = ? ORDER BY version
                    """, (rs, n) -> new HistoryEntry(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            rs.getObject(5, UUID.class), rs.getString(6), rs.getString(7), rs.getObject(8, UUID.class),
                            rs.getTimestamp(9).toInstant()), id);
            return new Detail(problem, history);
        });
    }

    /**
     * For other modules (WF-04 billing readiness), inside their own transaction (they check their own permission): the
     * open problems of these loads, and closed ones that still hold billing (A4.1).
     */
    public Map<UUID, List<OpenProblem>> openProblems(Collection<UUID> loadIds) {
        Map<UUID, List<OpenProblem>> found = new HashMap<>();
        if (loadIds.isEmpty()) {
            return found;
        }
        String ids = "{" + String.join(",", loadIds.stream().map(UUID::toString).toList()) + "}";
        jdbc.query("""
                SELECT p.id, p.load_id, p.problem_type, p.priority, p.billing_impact, p.responsible_membership, p.status, p.hold_set_by,
                       p.summary, p.opened_at, (SELECT h.changed_at FROM (SELECT e.version, e.changed_at, e.snapshot->>'billing_impact' AS impact,
                         lag(e.snapshot->>'billing_impact') OVER (ORDER BY e.version) AS before
                         FROM fleetops.load_problem_event e WHERE e.organization_id = p.organization_id AND e.problem_id = p.id) h
                       WHERE p.billing_impact = 'hold' AND h.impact = 'hold' AND h.before IS DISTINCT FROM 'hold'
                       ORDER BY h.version DESC LIMIT 1) AS hold_set_at
                FROM fleetops.load_problem p
                WHERE (p.status = 'open' OR p.billing_impact = 'hold') AND p.load_id = ANY (?::uuid[]) ORDER BY p.load_id, p.opened_at, p.id
                """, (RowCallbackHandler) rs -> found.computeIfAbsent(rs.getObject(2, UUID.class), k -> new java.util.ArrayList<>())
                        .add(new OpenProblem(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                                rs.getString(5), rs.getObject(6, UUID.class), rs.getString(7), rs.getObject(8, UUID.class), rs.getString(9),
                                rs.getTimestamp(10).toInstant(), rs.getTimestamp(11) == null ? null : rs.getTimestamp(11).toInstant())), ids);
        return found;
    }

    /**
     * For the action-required list (G-1, #155), inside the caller's transaction (it checks its own permission): every
     * open problem of the selected organization, on any load, and every closed one that still holds billing.
     */
    public List<OpenProblem> allOpenProblems() {
        return jdbc.query("""
                SELECT p.id, p.load_id, p.problem_type, p.priority, p.billing_impact, p.responsible_membership, p.status, p.hold_set_by,
                       p.summary, p.opened_at, (SELECT h.changed_at FROM (SELECT e.version, e.changed_at, e.snapshot->>'billing_impact' AS impact,
                         lag(e.snapshot->>'billing_impact') OVER (ORDER BY e.version) AS before
                         FROM fleetops.load_problem_event e WHERE e.organization_id = p.organization_id AND e.problem_id = p.id) h
                       WHERE p.billing_impact = 'hold' AND h.impact = 'hold' AND h.before IS DISTINCT FROM 'hold'
                       ORDER BY h.version DESC LIMIT 1) AS hold_set_at
                FROM fleetops.load_problem p WHERE p.status = 'open' OR p.billing_impact = 'hold' ORDER BY p.opened_at, p.id
                """, (rs, n) -> new OpenProblem(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getObject(6, UUID.class), rs.getString(7), rs.getObject(8, UUID.class), rs.getString(9),
                        rs.getTimestamp(10).toInstant(), rs.getTimestamp(11) == null ? null : rs.getTimestamp(11).toInstant()));
    }

    /** For #153: the load a problem belongs to (inside the caller's transaction; another organization's: empty). */
    public java.util.Optional<UUID> loadOfProblem(UUID problemId) {
        return jdbc.queryForList("SELECT load_id FROM fleetops.load_problem WHERE id = ?", UUID.class, problemId).stream().findFirst();
    }

    /** The signed-in member of the selected organization, or null (for read models that show per-person actions). */
    public UUID currentMemberOrNull() {
        try {
            return actor();
        } catch (Refusal e) {
            return null;
        }
    }

    // ---- helpers ----------------------------------------------------------------------------------------

    private UUID actor() {
        UUID user = TenantContext.current().user().orElseThrow(() -> new Refusal(403, "not-allowed")).value();
        return jdbc.queryForList("SELECT id FROM fleetops.membership WHERE user_id = ? AND status = 'active'", UUID.class, user)
                .stream().findFirst().orElseThrow(() -> new Refusal(403, "not-allowed"));
    }

    private void lockLoad(UUID load) {
        loads.lockedStatus(load).orElseThrow(() -> new Refusal(404, "not-found"));
    }

    private ProblemView lock(UUID load, UUID id, Integer expectedVersion) {
        ProblemView row = jdbc.query("SELECT " + COLUMNS + " FROM fleetops.load_problem WHERE load_id = ? AND id = ? FOR UPDATE",
                (rs, n) -> row(rs), load, id).stream().findFirst().orElseThrow(() -> new Refusal(404, "not-found"));
        if (expectedVersion == null || row.version() != expectedVersion) {
            throw new Refusal(409, "stale-version");
        }
        return row;
    }

    private ProblemView lockOpen(UUID load, UUID id, Integer expectedVersion) {
        ProblemView row = lock(load, id, expectedVersion);
        if (!row.status().equals("open")) {
            throw new Refusal(409, "invalid-transition");
        }
        return row;
    }

    /** Checks priority, billing impact and summary; returns the trimmed summary. */
    private static String fields(String priority, String impact, String summary) {
        if (priority == null || !PRIORITIES.contains(priority) || impact == null || !IMPACTS.contains(impact)) {
            throw new Refusal(400, "invalid-problem");
        }
        return text(summary, "invalid-problem");
    }

    private static String text(String value, String code) {
        String stripped = value == null ? null : value.strip();
        if (stripped == null || stripped.isEmpty() || stripped.length() > 300 || stripped.chars().anyMatch(ch -> ch < 0x20 && ch != '\n')) {
            throw new Refusal(400, code);
        }
        return stripped;
    }

    /** The responsible person is an active member of this organization (RLS keeps it to this organization). */
    private void requireResponsible(UUID membership) {
        if (membership == null || jdbc.queryForList("SELECT id FROM fleetops.membership WHERE id = ? AND status = 'active'",
                UUID.class, membership).isEmpty()) {
            throw new Refusal(400, "invalid-responsible");
        }
    }

    /** Optional evidence: a document the documents module stored for this same load (only clean-scanned files get one). */
    private void requireEvidence(UUID load, UUID document) {
        if (document != null && documents.storedDocuments(List.of(load)).getOrDefault(load, List.of()).stream()
                .noneMatch(d -> d.documentId().equals(document))) {
            throw new Refusal(404, "not-found");
        }
    }

    private ProblemView view(UUID load, UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM fleetops.load_problem WHERE load_id = ? AND id = ?", (rs, n) -> row(rs), load, id)
                .getFirst();
    }

    private static ProblemView row(java.sql.ResultSet rs) throws java.sql.SQLException {
        java.sql.Timestamp closed = rs.getTimestamp(16);
        return new ProblemView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getObject(6, UUID.class), rs.getString(7), rs.getObject(8, UUID.class), rs.getString(9),
                rs.getString(10), rs.getString(11), rs.getObject(12, UUID.class), rs.getTimestamp(13).toInstant(),
                rs.getObject(14, UUID.class), rs.getTimestamp(15).toInstant(), closed == null ? null : closed.toInstant(), rs.getInt(17),
                rs.getObject(18, UUID.class));
    }
}
