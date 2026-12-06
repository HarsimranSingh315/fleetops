package ca.fleetops.platform.membership.application;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.dao.DataAccessException;

import ca.fleetops.platform.audit.AuditLog;
import ca.fleetops.platform.authorization.Permission;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Members of the selected organization (ID-3a, PLT-04).
 * <ul>
 *   <li>Only owners and admins list members, change roles and remove members. Anyone may leave.</li>
 *   <li>Nobody changes their own roles. An admin can't give or take away the owner role, or remove an
 *       owner.</li>
 *   <li>The last active owner can't be removed, demoted or leave (enforced by the database trigger
 *       {@code fleetops.keep_an_owner}, which also holds when two owners act at the same time).</li>
 *   <li>A removed member loses access on their next request (CR-28); their roles are kept for history.</li>
 *   <li>The {@code driver} role is not managed here (CR-25) and is left untouched by role changes.</li>
 * </ul>
 */
@Service
public class MemberService {

    public record MemberView(UUID membershipId, UUID userId, String displayName, String email, List<String> roles,
            boolean you) {
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final AuditLog audit;

    public MemberService(JdbcTemplate jdbc, TransactionTemplate transactions, AuditLog audit) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.audit = audit;
    }

    public List<MemberView> list() {
        Caller.organization();
        return transactions.execute(status -> {
            Caller caller = Caller.load(jdbc);
            Roles.require(caller.roles(), Permission.MEMBERS_MANAGE);
            return jdbc.query("""
                    SELECT m.id, u.id, u.display_name, u.email,
                           coalesce(array_agg(r.role ORDER BY r.role) FILTER (WHERE r.role IS NOT NULL), '{}')
                    FROM fleetops.membership m
                    JOIN fleetops.user_account u ON u.id = m.user_id
                    LEFT JOIN fleetops.membership_role r ON r.organization_id = m.organization_id AND r.membership_id = m.id
                    WHERE m.status = 'active'
                    GROUP BY m.id, u.id, u.display_name, u.email
                    ORDER BY u.display_name, u.email
                    LIMIT 500""",
                    (rs, n) -> new MemberView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                            rs.getString(3), rs.getString(4), Caller.strings(rs.getArray(5)),
                            rs.getObject(2, UUID.class).equals(caller.userId())));
        });
    }

    /** Replaces the member's grantable roles with {@code requested}. */
    public List<String> changeRoles(UUID membershipId, List<String> requested) {
        Caller.organization();
        List<String> roles = Roles.checked(requested);
        return Caller.retryingDeadlocks(() -> lastOwnerChecked(() -> transactions.execute(status -> {
            Caller caller = Caller.load(jdbc);
            Target target = target(membershipId);
            if (target.userId().equals(caller.userId())) {
                throw new MembershipProblem(MembershipProblem.Kind.OWN_ROLES);
            }
            List<String> removed = new ArrayList<>(target.roles());
            removed.retainAll(Roles.GRANTABLE);
            removed.removeAll(roles);
            List<String> added = new ArrayList<>(roles);
            added.removeAll(target.roles());
            List<String> touched = new ArrayList<>(removed);
            touched.addAll(added);
            Roles.requireMayGrant(caller.roles(), touched, Permission.MEMBERS_MANAGE);
            for (String role : removed) {
                jdbc.update("DELETE FROM fleetops.membership_role WHERE organization_id = ? AND membership_id = ? AND role = ?",
                        caller.organizationId(), membershipId, role);
            }
            for (String role : added) {
                jdbc.update("INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, ?)",
                        caller.organizationId(), membershipId, role);
            }
            jdbc.update("UPDATE fleetops.membership SET updated_at = now(), version = version + 1 WHERE id = ?",
                    membershipId);
            List<String> now = roles(membershipId);
            if (!removed.isEmpty() || !added.isEmpty()) {
                // FND-16 (SEC-08): one event per change, committed with it.
                audit.rolesChanged(caller.organizationId(), caller.userId(), membershipId, target.roles(), now);
            }
            return now;
        })));
    }

    /** Removes a member, or lets the caller leave. */
    public void remove(UUID membershipId) {
        Caller.organization();
        Caller.retryingDeadlocks(() -> lastOwnerChecked(() -> transactions.execute(status -> {
            Caller caller = Caller.load(jdbc);
            Target target = target(membershipId);
            boolean leaving = target.userId().equals(caller.userId());
            if (leaving) {
                Roles.require(caller.roles(), Permission.MEMBERSHIP_LEAVE);
            } else {
                Roles.requireMayGrant(caller.roles(), target.roles(), Permission.MEMBERS_MANAGE);
            }
            jdbc.update("""
                    UPDATE fleetops.membership SET status = 'removed', updated_at = now(), version = version + 1
                    WHERE id = ? AND status = 'active'""", membershipId);
            return null;
        })));
    }

    private record Target(UUID userId, List<String> roles) {
    }

    /**
     * An active membership of the selected organization (row-level security hides every other one), LOCKED
     * before its roles are read. Every role change locks the same row first (V202612052200), so a concurrent
     * change to the target's roles (for example a promotion to owner) either finishes before this read or
     * waits until this transaction ends: the decision about the target can't be based on stale roles.
     */
    private Target target(UUID membershipId) {
        List<UUID> locked = jdbc.queryForList(
                "SELECT user_id FROM fleetops.membership WHERE id = ? AND status = 'active' FOR NO KEY UPDATE",
                UUID.class, membershipId);
        if (locked.isEmpty()) {
            throw new MembershipProblem(MembershipProblem.Kind.NOT_FOUND);
        }
        // A new statement after the lock: it sees every role change committed before the lock was granted.
        return new Target(locked.get(0), jdbc.queryForList(
                "SELECT role FROM fleetops.membership_role WHERE membership_id = ? ORDER BY role", String.class, membershipId));
    }

    private List<String> roles(UUID membershipId) {
        return jdbc.queryForList(
                "SELECT role FROM fleetops.membership_role WHERE membership_id = ? ORDER BY role", String.class, membershipId);
    }

    private static <T> T lastOwnerChecked(java.util.function.Supplier<T> work) {
        try {
            return work.get();
        } catch (DataAccessException e) {
            if (Caller.LAST_OWNER_STATE.equals(Caller.sqlState(e))) {
                throw new MembershipProblem(MembershipProblem.Kind.LAST_OWNER);
            }
            throw e;
        }
    }
}
