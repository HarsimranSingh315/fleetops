package ca.fleetops.platform.membership.application;

import java.sql.Array;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import ca.fleetops.platform.tenancy.application.TenantContext;
import ca.fleetops.platform.tenancy.domain.TenantId;
import ca.fleetops.platform.tenancy.domain.UserId;

/**
 * The signed-in person acting in the selected organization, read inside the current transaction (so it is
 * the same snapshot the change runs against), plus small helpers shared by the membership services.
 */
record Caller(UUID organizationId, UUID userId, UUID membershipId, List<String> roles) {

    static final String LAST_OWNER_STATE = "FO409";
    static final String INVITATION_NOT_VALID_STATE = "FO404";
    static final String UNIQUE_VIOLATION_STATE = "23505";
    /** Raised by the database when anything is written in a suspended organization (V202612060900). */
    static final String ORGANIZATION_SUSPENDED_STATE = "FO423";
    /** Raised by the database when anything is written in a closed organization (V202612060900). */
    static final String ORGANIZATION_CLOSED_STATE = "FO410";

    /** The selected organization, or {@code ORGANIZATION_REQUIRED}. */
    static TenantId organization() {
        return TenantContext.current().organization()
                .orElseThrow(() -> new MembershipProblem(MembershipProblem.Kind.ORGANIZATION_REQUIRED));
    }

    static UserId person() {
        return TenantContext.current().user()
                .orElseThrow(() -> new MembershipProblem(MembershipProblem.Kind.NOT_ALLOWED));
    }

    /** Must run inside a transaction for the selected organization (row-level security limits it). */
    static Caller load(JdbcTemplate jdbc) {
        UUID organization = organization().value();
        UUID user = person().value();
        List<Caller> found = jdbc.query("""
                SELECT m.id, coalesce(array_agg(r.role) FILTER (WHERE r.role IS NOT NULL), '{}')
                FROM fleetops.membership m
                LEFT JOIN fleetops.membership_role r ON r.organization_id = m.organization_id AND r.membership_id = m.id
                WHERE m.user_id = ? AND m.status = 'active'
                GROUP BY m.id""",
                (rs, n) -> new Caller(organization, user, rs.getObject(1, UUID.class), strings(rs.getArray(2))),
                user);
        if (found.size() != 1) {
            throw new MembershipProblem(MembershipProblem.Kind.NOT_FOUND);
        }
        return found.get(0);
    }

    static List<String> strings(Array array) throws SQLException {
        return List.of((String[]) array.getArray());
    }

    /** The SQLSTATE of the database error behind {@code e}, or null. */
    static String sqlState(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }

    /**
     * Runs {@code work} (one transaction) and retries it when PostgreSQL ends it to break a deadlock. That
     * happens when two people change each other's memberships at the same moment: each request holds its
     * own membership row (CR-28), and each change needs the other's. The retry sees the first change
     * committed and decides again (for example: refused, last owner).
     */
    static <T> T retryingDeadlocks(Supplier<T> work) {
        for (int attempt = 1; ; attempt++) {
            try {
                return work.get();
            } catch (PessimisticLockingFailureException e) {
                if (attempt >= 3) {
                    throw e;
                }
            } catch (DataAccessException e) {
                if (attempt >= 3 || !"40P01".equals(sqlState(e))) {
                    throw e;
                }
            }
        }
    }
}
