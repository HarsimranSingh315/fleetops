package ca.fleetops.platform.authorization;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import ca.fleetops.testsupport.PostgresIntegrationTest;

/**
 * ID-4 (founder clarification, #19): no stale authorization decision. While a member's request is running
 * (it holds its membership row, CR-28), a change to that member's roles waits; the request keeps the roles
 * it checked until it ends, and the next request sees the new roles. Real PostgreSQL, API role.
 */
@SpringBootTest
class RoleChangeLockTest extends PostgresIntegrationTest {

    @Test
    void SEC07_roleChangeWaitsForTheMembersRunningRequest() throws Exception {
        UUID org = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        UUID membership = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", org, "rl-" + org.toString().substring(0, 8));
        admin("INSERT INTO fleetops.user_account (id, email, display_name) VALUES (?, ?, 'Synthetic Admin')", user, user + "@example.test");
        admin("INSERT INTO fleetops.membership (id, organization_id, user_id) VALUES (?, ?, ?)", membership, org, user);
        admin("INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, 'owner')", org, membership);
        UUID other = UUID.randomUUID();
        UUID otherMembership = UUID.randomUUID();
        admin("INSERT INTO fleetops.user_account (id, email, display_name) VALUES (?, ?, 'Synthetic Owner')", other, other + "@example.test");
        admin("INSERT INTO fleetops.membership (id, organization_id, user_id) VALUES (?, ?, ?)", otherMembership, org, other);
        admin("INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, 'owner')", org, otherMembership);

        try (Connection request = connectAs(APP, APP_PASSWORD); Connection change = connectAs(APP, APP_PASSWORD)) {
            // The member's request: as MembershipGate does, it holds its own membership row for the transaction.
            begin(request, org, user);
            query(request, "SELECT 1 FROM fleetops.membership WHERE id = ? FOR SHARE", membership);
            assertThat(roles(request, membership)).containsExactly("owner");

            // Meanwhile the other owner takes that member's owner role away.
            begin(change, org, other);
            ExecutorService pool = Executors.newSingleThreadExecutor();
            Future<?> demotion = pool.submit(() -> {
                update(change, "DELETE FROM fleetops.membership_role WHERE membership_id = ? AND role = 'owner'", membership);
                update(change, "INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, 'dispatcher')",
                        org, membership);
                change.commit();
                return null;
            });
            Thread.sleep(400);
            assertThat(demotion.isDone()).as("the role change waits for the running request").isFalse();
            assertThat(roles(request, membership)).as("the running request keeps the roles it checked").containsExactly("owner");
            request.commit();
            demotion.get(10, TimeUnit.SECONDS);
            pool.shutdown();

            // The member's next request sees the new roles.
            begin(request, org, user);
            assertThat(roles(request, membership)).containsExactly("dispatcher");
            request.commit();
        }
    }

    private static void begin(Connection c, UUID org, UUID user) throws SQLException {
        c.setAutoCommit(false);
        query(c, "SELECT set_config('app.org_id', ?, true), set_config('app.user_id', ?, true)", org.toString(), user.toString());
    }

    private static List<String> roles(Connection c, UUID membership) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("SELECT role FROM fleetops.membership_role WHERE membership_id = ? ORDER BY role")) {
            s.setObject(1, membership);
            List<String> roles = new ArrayList<>();
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    roles.add(rs.getString(1));
                }
            }
            return roles;
        }
    }

    private static void query(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement s = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                s.setObject(i + 1, params[i]);
            }
            s.executeQuery().close();
        }
    }

    private static void update(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement s = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                s.setObject(i + 1, params[i]);
            }
            s.executeUpdate();
        }
    }

    private static void admin(String sql, Object... params) throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                s.setObject(i + 1, params[i]);
            }
            s.executeUpdate();
        }
    }
}
