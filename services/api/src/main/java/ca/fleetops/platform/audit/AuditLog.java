package ca.fleetops.platform.audit;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Writes the audit events the API builds itself (FND-16, SEC-08). Most events are written by the
 * database where the change happens (V202612061000: invitations, removals, operator actions), so they
 * can't be forgotten and always commit with the change. This class covers the two the database can't
 * see as one change: a role change (several role rows) and a refused request.
 */
@Component
public class AuditLog {

    /** Log marker for monitoring (REL-11): an audit event could not be written. */
    public static final String WRITE_FAILED = "AUDIT_WRITE_FAILED";

    private static final Logger LOG = LoggerFactory.getLogger(AuditLog.class);
    private static final Pattern ROLE = Pattern.compile("^[a-z_]{1,40}$");

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public AuditLog(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    /**
     * Inside the role change's own transaction: the change and its event commit together, or neither.
     * The database only accepts it for the current person and organization (row-level security).
     */
    public void rolesChanged(UUID organization, UUID actor, UUID membership, List<String> from, List<String> to) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A role change is audited inside its own transaction");
        }
        jdbc.update("""
                INSERT INTO fleetops.audit_event
                    (organization_id, actor_kind, actor_user_id, action, outcome, target_type, target_id, details, request_id)
                VALUES (?, 'person', ?, 'membership.roles_changed', 'succeeded', 'membership', ?, ?::jsonb,
                        nullif(current_setting('app.request_id', true), '')::uuid)""",
                organization, actor, membership, "{\"from_roles\":" + json(from) + ",\"to_roles\":" + json(to) + "}");
    }

    /**
     * A refused write, in its own transaction (the refused action was rolled back). The database keeps
     * the organization only if the person is a member of it. A failure never changes the answer the
     * person already got: it is logged with {@value #WRITE_FAILED} so the operator can be alerted.
     */
    public void refusal(UUID actor, UUID organization, String endpoint, String code) {
        try {
            transactions.executeWithoutResult(status -> jdbc.queryForList(
                    "SELECT fleetops.record_refusal(?, ?, ?, ?)", actor, organization, endpoint, code));
        } catch (RuntimeException e) {
            LOG.error("{} action=request.refused endpoint={} code={} error={}", WRITE_FAILED, endpoint, code,
                    e.getClass().getSimpleName());
        }
    }

    private static String json(List<String> roles) {
        return roles.stream().sorted().map(role -> {
            if (!ROLE.matcher(role).matches()) {
                throw new IllegalArgumentException("Not a role name");
            }
            return "\"" + role + "\"";
        }).collect(Collectors.joining(",", "[", "]"));
    }
}
