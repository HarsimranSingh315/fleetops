package ca.fleetops.platform.authorization;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import ca.fleetops.platform.tenancy.application.TenantContext;

/**
 * The second permission check (ID-4, SEC-07): business modules call this inside the transaction that reads
 * or writes, so they see the caller's CURRENT roles in the same snapshot as the change. A role change locks
 * the member's row, which every request of that member holds (V202612052200), so a concurrent change can't
 * slip in between this check and the write. Roles come from PostgreSQL, never from the token.
 */
@Component
public class CurrentPermissions {

    private final JdbcTemplate jdbc;

    public CurrentPermissions(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * True when the signed-in person's current roles in the selected organization grant {@code permission}.
     * False without a person or an organization. Must run inside a transaction (row-level security limits
     * the query to the selected organization).
     */
    public boolean allow(Permission permission) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Check permissions inside the transaction that uses them");
        }
        TenantContext.Current current = TenantContext.current();
        if (current.user().isEmpty() || current.organization().isEmpty()) {
            return false;
        }
        List<String> roles = jdbc.queryForList("""
                SELECT r.role FROM fleetops.membership m
                JOIN fleetops.membership_role r ON r.organization_id = m.organization_id AND r.membership_id = m.id
                WHERE m.user_id = ? AND m.status = 'active'""", String.class, current.user().get().value());
        return RolePermissions.allows(roles, permission);
    }
}
