package ca.fleetops.platform.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import ca.fleetops.testsupport.PostgresIntegrationTest;

/**
 * FND-08 (#12) acceptance: organizations and memberships (PLT-01, PLT-02) with row-level security
 * enabled, forced and denying when no tenant is set (SEC-02), and composite foreign keys (SEC-03).
 *
 * <p>Everything runs through the API's own pool ({@code fleetops_app}). The tenant is set the way
 * FND-09 will set it: {@code set_config('app.org_id', ..., true)} inside one transaction. All data is
 * synthetic and every test makes its own organizations, so tests don't depend on each other.
 */
@SpringBootTest
class TenantIsolationTest extends PostgresIntegrationTest {

    private static final String CHECK_VIOLATION = "23514";
    private static final String UNIQUE_VIOLATION = "23505";
    private static final String FOREIGN_KEY_VIOLATION = "23503";
    private static final String INSUFFICIENT_PRIVILEGE = "42501";

    @Autowired
    DataSource apiDataSource;

    private UUID orgA;
    private UUID orgB;
    private UUID userA;
    private UUID userB;
    private UUID membershipA;

    @BeforeEach
    void twoSyntheticCarriers() throws SQLException {
        orgA = createOrganization("carrier-a-" + shortId());
        orgB = createOrganization("carrier-b-" + shortId());
        userA = createUser("dispatch-" + shortId() + "@example.test");
        userB = createUser("owner-" + shortId() + "@example.test");
        membershipA = addMember(orgA, userA, "dispatcher", "accounting");
        addMember(orgB, userB, "owner");
    }

    // ---- PLT-01 -------------------------------------------------------------------------------

    @Test
    void PLT01_organizationIdCannotChange() {
        expectState(CHECK_VIOLATION, () -> inTenant(orgA, null, c ->
                update(c, "UPDATE fleetops.organization SET id = gen_random_uuid() WHERE id = ?", orgA)));
    }

    @Test
    void PLT01_slugIsUniqueAndWellFormed() throws SQLException {
        String slug = "unique-" + shortId();
        createOrganization(slug);
        expectState(UNIQUE_VIOLATION, () -> createOrganization(slug));
        expectState(CHECK_VIOLATION, () -> createOrganization("Has Spaces"));
        expectState(CHECK_VIOLATION, () -> createOrganization("UPPER-" + shortId()));
        expectState(CHECK_VIOLATION, () -> createOrganization("-starts-with-dash"));
    }

    @Test
    void PLT01_statusIsActiveSuspendedOrClosed() throws SQLException {
        inTenant(orgA, null, c -> {
            assertThat(strings(c, "SELECT status FROM fleetops.organization")).containsExactly("active");
            update(c, "UPDATE fleetops.organization SET status = 'suspended' WHERE id = ?", orgA);
        });
        expectState(CHECK_VIOLATION, () -> inTenant(orgA, null, c ->
                update(c, "UPDATE fleetops.organization SET status = 'paused' WHERE id = ?", orgA)));
    }

    // ---- PLT-02 -------------------------------------------------------------------------------

    @Test
    void PLT02_memberHasOneOrMoreKnownRoles() throws SQLException {
        inTenant(orgA, null, c -> assertThat(strings(c,
                "SELECT role FROM fleetops.membership_role WHERE membership_id = ? ORDER BY role", membershipA))
                .containsExactly("accounting", "dispatcher"));
        expectState(CHECK_VIOLATION, () -> inTenant(orgA, null, c -> update(c,
                "INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, 'superuser')",
                orgA, membershipA)));
    }

    @Test
    void PLT02_personIsMemberOnlyOncePerOrganization() {
        expectState(UNIQUE_VIOLATION, () -> addMember(orgA, userA, "driver"));
    }

    @Test
    void PLT02_personInTwoOrganizationsSeesOnlyTheSelectedOne() throws SQLException {
        UUID both = createUser("both-" + shortId() + "@example.test");
        addMember(orgA, both, "driver");
        addMember(orgB, both, "support");
        inTenant(orgA, both, c -> {
            assertThat(uuids(c, "SELECT organization_id FROM fleetops.membership WHERE user_id = ?", both))
                    .containsExactly(orgA);
            assertThat(uuids(c, "SELECT id FROM fleetops.organization")).containsExactly(orgA);
        });
    }

    @Test
    void PLT02_organizationSeesOnlyItsOwnPeople() throws SQLException {
        inTenant(orgA, null, c -> {
            assertThat(uuids(c, "SELECT id FROM fleetops.user_account")).containsExactly(userA);
        });
        // The person can always read their own account (FND-12 sets app.user_id at sign-in).
        inTenant(null, userB, c -> assertThat(uuids(c, "SELECT id FROM fleetops.user_account")).containsExactly(userB));
    }

    // ---- SEC-02 -------------------------------------------------------------------------------

    @Test
    void SEC02_queryWithoutTenantReturnsNoRows() throws SQLException {
        inTenant(null, null, c -> {
            for (String table : List.of("organization", "membership", "membership_role", "user_account")) {
                assertThat(strings(c, "SELECT count(*) FROM fleetops." + table)).as(table).containsExactly("0");
            }
        });
    }

    @Test
    void SEC02_tenantSeesOnlyItsOwnRows() throws SQLException {
        inTenant(orgB, null, c -> {
            assertThat(uuids(c, "SELECT id FROM fleetops.organization")).containsExactly(orgB);
            assertThat(uuids(c, "SELECT organization_id FROM fleetops.membership")).containsOnly(orgB);
            assertThat(uuids(c, "SELECT organization_id FROM fleetops.membership_role")).containsOnly(orgB);
            // Asking for tenant A's row by id finds nothing, so the API can answer 404 (SEC-01).
            assertThat(uuids(c, "SELECT id FROM fleetops.organization WHERE id = ?", orgA)).isEmpty();
        });
    }

    @Test
    void SEC02_cannotWriteOrMoveRowsIntoAnotherTenant() throws SQLException {
        UUID stranger = createUser("stranger-" + shortId() + "@example.test");
        expectState(INSUFFICIENT_PRIVILEGE, () -> inTenant(orgB, null, c -> update(c,
                "INSERT INTO fleetops.membership (organization_id, user_id) VALUES (?, ?)", orgA, stranger)));
        inTenant(orgB, null, c -> {
            // Tenant B can't see tenant A's membership, so this update touches nothing.
            assertThat(update(c, "UPDATE fleetops.membership SET status = 'removed' WHERE id = ?", membershipA))
                    .isZero();
        });
        expectState(INSUFFICIENT_PRIVILEGE, () -> inTenant(orgA, null, c -> update(c,
                "UPDATE fleetops.membership SET organization_id = ? WHERE id = ?", orgB, membershipA)));
    }

    @Test
    void SEC02_everyTenantTableHasRowLevelSecurityEnabledAndForced() throws SQLException {
        try (Connection c = apiDataSource.getConnection()) {
            List<String> unprotected = strings(c, """
                    SELECT cl.relname FROM pg_class cl
                    JOIN pg_namespace n ON n.oid = cl.relnamespace
                    WHERE n.nspname = 'fleetops' AND cl.relkind IN ('r', 'p')
                      AND cl.relname <> 'flyway_schema_history'
                      AND (NOT cl.relrowsecurity OR NOT cl.relforcerowsecurity
                           OR NOT EXISTS (SELECT 1 FROM pg_policy p WHERE p.polrelid = cl.oid))
                    ORDER BY 1""");
            assertThat(unprotected).as("tables without forced RLS and a policy").isEmpty();
        }
    }

    // ---- SEC-03 -------------------------------------------------------------------------------

    @Test
    void SEC03_crossTenantForeignKeyInsertFails() {
        // Tenant B tries to attach a role to tenant A's membership. The composite key
        // (organization_id, membership_id) has no match in B, so the database refuses.
        expectState(FOREIGN_KEY_VIOLATION, () -> inTenant(orgB, null, c -> update(c,
                "INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, 'admin')",
                orgB, membershipA)));
    }

    @Test
    void SEC03_everyForeignKeyBetweenTenantTablesIncludesOrganization() throws SQLException {
        try (Connection c = apiDataSource.getConnection()) {
            List<String> unsafe = strings(c, """
                    SELECT con.conname FROM pg_constraint con
                    JOIN pg_class src ON src.oid = con.conrelid
                    JOIN pg_class dst ON dst.oid = con.confrelid
                    JOIN pg_namespace n ON n.oid = src.relnamespace
                    WHERE con.contype = 'f' AND n.nspname = 'fleetops'
                      AND EXISTS (SELECT 1 FROM pg_attribute a WHERE a.attrelid = src.oid
                                  AND a.attname = 'organization_id' AND NOT a.attisdropped)
                      AND EXISTS (SELECT 1 FROM pg_attribute a WHERE a.attrelid = dst.oid
                                  AND a.attname = 'organization_id' AND NOT a.attisdropped)
                      AND NOT EXISTS (SELECT 1 FROM unnest(con.conkey) k
                                      JOIN pg_attribute a ON a.attrelid = src.oid AND a.attnum = k
                                      WHERE a.attname = 'organization_id')
                    ORDER BY 1""");
            assertThat(unsafe).as("foreign keys between tenant tables without organization_id").isEmpty();
        }
    }

    // ---- helpers ------------------------------------------------------------------------------

    @FunctionalInterface
    interface Work {
        void run(Connection connection) throws SQLException;
    }

    /** One transaction with the tenant (and optionally the signed-in person) set, then commit. */
    private void inTenant(UUID orgId, UUID userId, Work work) throws SQLException {
        try (Connection c = apiDataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                if (orgId != null) {
                    query(c, "SELECT set_config('app.org_id', ?, true)", orgId.toString());
                }
                if (userId != null) {
                    query(c, "SELECT set_config('app.user_id', ?, true)", userId.toString());
                }
                work.run(c);
                c.commit();
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    private UUID createOrganization(String slug) throws SQLException {
        UUID id = UUID.randomUUID();
        inTenant(id, null, c -> update(c,
                "INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, slug));
        return id;
    }

    private UUID createUser(String email) throws SQLException {
        UUID id = UUID.randomUUID();
        inTenant(null, id, c -> update(c,
                "INSERT INTO fleetops.user_account (id, email, display_name) VALUES (?, ?, 'Synthetic Person')",
                id, email));
        return id;
    }

    private UUID addMember(UUID orgId, UUID userId, String... roles) throws SQLException {
        UUID id = UUID.randomUUID();
        inTenant(orgId, null, c -> {
            update(c, "INSERT INTO fleetops.membership (id, organization_id, user_id) VALUES (?, ?, ?)",
                    id, orgId, userId);
            for (String role : roles) {
                update(c, "INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, ?)",
                        orgId, id, role);
            }
        });
        return id;
    }

    private static void expectState(String sqlState, ThrowingRunnable action) {
        SQLException error = assertThrows(SQLException.class, action::run);
        assertThat(error.getSQLState()).as(error.getMessage()).isEqualTo(sqlState);
    }

    @FunctionalInterface
    interface ThrowingRunnable {
        void run() throws SQLException;
    }

    private static int update(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement s = prepare(c, sql, params)) {
            return s.executeUpdate();
        }
    }

    private static void query(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement s = prepare(c, sql, params); ResultSet rs = s.executeQuery()) {
            rs.next();
        }
    }

    private static List<String> strings(Connection c, String sql, Object... params) throws SQLException {
        List<String> values = new ArrayList<>();
        try (PreparedStatement s = prepare(c, sql, params); ResultSet rs = s.executeQuery()) {
            while (rs.next()) {
                values.add(rs.getString(1));
            }
        }
        return values;
    }

    private static List<UUID> uuids(Connection c, String sql, Object... params) throws SQLException {
        List<UUID> values = new ArrayList<>();
        for (String s : strings(c, sql, params)) {
            values.add(UUID.fromString(s));
        }
        return values;
    }

    private static PreparedStatement prepare(Connection c, String sql, Object... params) throws SQLException {
        PreparedStatement s = c.prepareStatement(sql);
        for (int i = 0; i < params.length; i++) {
            s.setObject(i + 1, params[i]);
        }
        return s;
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
