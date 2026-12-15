package ca.fleetops.billing.application;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Component;

import ca.fleetops.platform.tenancy.application.TenantContext;

/**
 * Reads of work ownership (#153): load owners, item assignments, active members and the caller. Used inside the
 * caller's transaction (row-level security keeps every query to the selected organization); no permission checks here.
 */
@Component
public class WorkOwnershipStore {

    /** The current assignment of an item. {@code assignee} is null after an unassignment or a give-back. */
    public record Assignment(String itemKey, UUID loadId, UUID assignee, String change, int version) {
    }

    /** The current default owner of a load. {@code owner} is null after it was cleared. */
    public record LoadOwner(UUID loadId, UUID owner, int version) {
    }

    /** The signed-in member and their roles; null member when they have no active membership here. */
    public record Me(UUID member, Set<String> roles) {
    }

    /** One version of an assignment or load owner, for history views. */
    public record Change(int version, UUID person, String change, String reason, UUID changedBy, Instant changedAt) {
    }

    private final JdbcTemplate jdbc;

    public WorkOwnershipStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static String ids(Collection<UUID> ids) {
        return "{" + String.join(",", ids.stream().map(UUID::toString).toList()) + "}";
    }

    public Map<String, Assignment> assignmentsOfLoads(Collection<UUID> loadIds) {
        Map<String, Assignment> found = new HashMap<>();
        if (loadIds.isEmpty()) {
            return found;
        }
        jdbc.query("SELECT item_key, load_id, assignee_membership, change, version FROM fleetops.work_assignment WHERE load_id = ANY (?::uuid[])",
                (RowCallbackHandler) rs -> found.put(rs.getString(1), new Assignment(rs.getString(1), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getInt(5))), ids(loadIds));
        return found;
    }

    public Map<UUID, LoadOwner> ownersOfLoads(Collection<UUID> loadIds) {
        Map<UUID, LoadOwner> found = new HashMap<>();
        if (loadIds.isEmpty()) {
            return found;
        }
        jdbc.query("SELECT load_id, owner_membership, version FROM fleetops.load_owner WHERE load_id = ANY (?::uuid[])",
                (RowCallbackHandler) rs -> found.put(rs.getObject(1, UUID.class), new LoadOwner(rs.getObject(1, UUID.class),
                        rs.getObject(2, UUID.class), rs.getInt(3))), ids(loadIds));
        return found;
    }

    /** Active members of the selected organization. */
    public Set<UUID> activeMembers() {
        return new HashSet<>(jdbc.queryForList("SELECT id FROM fleetops.membership WHERE status = 'active'", UUID.class));
    }

    /** The roles of an active member, or empty when the member isn't active here. */
    public Set<String> rolesOf(UUID member) {
        return new HashSet<>(jdbc.queryForList("""
                SELECT r.role FROM fleetops.membership m
                JOIN fleetops.membership_role r ON r.organization_id = m.organization_id AND r.membership_id = m.id
                WHERE m.id = ? AND m.status = 'active'""", String.class, member));
    }

    public Me me() {
        UUID user = TenantContext.current().user().map(u -> u.value()).orElse(null);
        if (user == null) {
            return new Me(null, Set.of());
        }
        UUID member = jdbc.queryForList("SELECT id FROM fleetops.membership WHERE user_id = ? AND status = 'active'", UUID.class, user)
                .stream().findFirst().orElse(null);
        return new Me(member, member == null ? Set.of() : rolesOf(member));
    }

    /** The signed-in member as a {@link Viewer}. */
    public Viewer viewer() {
        Me me = me();
        return new Viewer(me.member(), me.roles());
    }

    /** Another member as a {@link Viewer}: no roles (so no permissions) when not an active member here. */
    public Viewer viewerOf(UUID member) {
        Set<String> roles = rolesOf(member);
        return new Viewer(roles.isEmpty() ? null : member, roles);
    }

    /** A person as the work screens name them (G-5): no email, phone or other contact details. */
    public record Person(UUID membershipId, String displayName, boolean active, Set<String> roles) {
    }

    /** Active members with at least one office role (drivers only are left out), by name; at most {@code limit} rows. */
    public List<Person> officeMembers(int limit) {
        return jdbc.query("""
                SELECT m.id, u.display_name, array_agg(r.role ORDER BY r.role)
                FROM fleetops.membership m
                JOIN fleetops.user_account u ON u.id = m.user_id
                JOIN fleetops.membership_role r ON r.organization_id = m.organization_id AND r.membership_id = m.id
                WHERE m.status = 'active'
                GROUP BY m.id, u.display_name
                HAVING bool_or(r.role <> 'driver')
                ORDER BY u.display_name, m.id
                LIMIT ?""", (rs, n) -> new Person(rs.getObject(1, UUID.class), rs.getString(2), true,
                Set.of((String[]) rs.getArray(3).getArray())), limit);
    }

    /**
     * Names for the work list (G-5): active office members, plus anyone, active or not, named in this organization's
     * assignments, load owners or problems (so old history stays readable). Names and status only. A person who is no
     * longer an active member is listed with a null name: the database shows an account to an organization only
     * through an active membership there (user_account policy), and this read doesn't go around that.
     */
    public List<Person> people(int limit) {
        return jdbc.query("""
                SELECT m.id, u.display_name, m.status = 'active'
                FROM fleetops.membership m
                LEFT JOIN fleetops.user_account u ON u.id = m.user_id
                WHERE (m.status = 'active' AND EXISTS (SELECT 1 FROM fleetops.membership_role r
                        WHERE r.organization_id = m.organization_id AND r.membership_id = m.id AND r.role <> 'driver'))
                   OR m.id IN (SELECT assignee_membership FROM fleetops.work_assignment_event
                               UNION SELECT changed_by FROM fleetops.work_assignment_event
                               UNION SELECT owner_membership FROM fleetops.load_owner_event
                               UNION SELECT changed_by FROM fleetops.load_owner_event
                               UNION SELECT responsible_membership FROM fleetops.load_problem)
                ORDER BY u.display_name NULLS LAST, m.id
                LIMIT ?""", (rs, n) -> new Person(rs.getObject(1, UUID.class), rs.getString(2), rs.getBoolean(3), Set.of()), limit);
    }

    /** Roles of every active member of the selected organization, in one query. */
    public Map<UUID, Set<String>> rolesOfActiveMembers() {
        Map<UUID, Set<String>> found = new HashMap<>();
        jdbc.query("""
                SELECT m.id, r.role FROM fleetops.membership m
                JOIN fleetops.membership_role r ON r.organization_id = m.organization_id AND r.membership_id = m.id
                WHERE m.status = 'active'""", (RowCallbackHandler) rs -> found.computeIfAbsent(rs.getObject(1, UUID.class),
                k -> new HashSet<>()).add(rs.getString(2)));
        return found;
    }

    public List<Change> assignmentHistory(String itemKey) {
        return jdbc.query("""
                SELECT version, assignee_membership, change, reason, changed_by, changed_at FROM fleetops.work_assignment_event
                WHERE item_key = ? ORDER BY version""", (rs, n) -> new Change(rs.getInt(1), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getString(4), rs.getObject(5, UUID.class), rs.getTimestamp(6).toInstant()), itemKey);
    }

    public List<Change> loadOwnerHistory(UUID load) {
        return jdbc.query("""
                SELECT version, owner_membership, reason, changed_by, changed_at FROM fleetops.load_owner_event
                WHERE load_id = ? ORDER BY version""", (rs, n) -> new Change(rs.getInt(1), rs.getObject(2, UUID.class),
                rs.getObject(2, UUID.class) == null ? "cleared" : "set", rs.getString(3), rs.getObject(4, UUID.class),
                rs.getTimestamp(5).toInstant()), load);
    }
}
