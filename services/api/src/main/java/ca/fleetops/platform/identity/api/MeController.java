package ca.fleetops.platform.identity.api;

import ca.fleetops.platform.authorization.Access;
import ca.fleetops.platform.authorization.AccessLevel;
import ca.fleetops.platform.authorization.RolePermissions;
import java.sql.Array;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import ca.fleetops.platform.tenancy.application.TenantContext;

/**
 * {@code GET /api/v1/me}: the signed-in person's own account and active memberships (ID-1, PLT-02).
 * Without an organization selected it lists every active membership (the organization picker); with one
 * selected, row-level security limits it to that organization. Nothing here reads another person's data.
 */
@RestController
public class MeController {

    /**
     * {@code organizationStatus}: {@code active} or {@code suspended} (read only, PLT-05); closed ones aren't listed.
     * G-8 (#94): {@code membershipId} is this person's membership in that organization (the ID the work list uses for
     * people); {@code permissions} are the permission keys their current roles grant there, from the same matrix every
     * request is checked against, and only reading ones while the organization is suspended. They are for showing
     * what a person may do: the API checks every request again and never trusts what a client says it may do.
     */
    public record Membership(UUID organizationId, String organizationName, String organizationSlug, List<String> roles,
            String organizationStatus, UUID membershipId, List<String> permissions) {
    }

    public record Me(UUID userId, String displayName, String email, UUID selectedOrganizationId,
            List<Membership> memberships) {
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public MeController(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    @GetMapping("/api/v1/me")
    @Access(AccessLevel.ACCOUNT)
    public Me me() {
        UUID user = TenantContext.current().user().orElseThrow().value();
        UUID selected = TenantContext.current().organization().map(o -> o.value()).orElse(null);
        return transactions.execute(status -> {
            Me person = jdbc.queryForObject(
                    "SELECT id, display_name, email FROM fleetops.user_account WHERE id = ?",
                    (rs, n) -> new Me(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), selected, List.of()),
                    user);
            List<Membership> memberships = jdbc.query("""
                    SELECT m.organization_id, o.name, o.slug,
                           coalesce(array_agg(r.role ORDER BY r.role) FILTER (WHERE r.role IS NOT NULL), '{}'), o.status, m.id
                    FROM fleetops.membership m
                    JOIN fleetops.organization o ON o.id = m.organization_id
                    LEFT JOIN fleetops.membership_role r
                           ON r.organization_id = m.organization_id AND r.membership_id = m.id
                    WHERE m.user_id = ? AND m.status = 'active'
                    GROUP BY m.organization_id, o.name, o.slug, o.status, m.id
                    ORDER BY o.name""",
                    (rs, n) -> {
                        List<String> roles = roles(rs.getArray(4));
                        return new Membership(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), roles, rs.getString(5),
                                rs.getObject(6, UUID.class), RolePermissions.effective(roles, rs.getString(5)));
                    },
                    user);
            return new Me(person.userId(), person.displayName(), person.email(), selected, memberships);
        });
    }

    private static List<String> roles(Array array) throws java.sql.SQLException {
        return List.of((String[]) array.getArray());
    }
}
