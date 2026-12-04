package ca.fleetops.platform.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import ca.fleetops.testsupport.PostgresIntegrationTest;

/**
 * FND-07 (#11) acceptance, CR-13 and ADR-004: the API's database role can't ALTER, DROP or bypass
 * row-level security, and owns no table. Migrations run as the owner role.
 *
 * <p>Each test gets a small probe table created by the owner, with row-level security enabled and
 * forced and a tenant policy of the same shape FND-08 will use. The API's own connection pool
 * ({@code fleetops_app}) is then used to try things it must not be able to do.
 */
@SpringBootTest
class DatabaseRolesTest extends PostgresIntegrationTest {

    private static final String INSUFFICIENT_PRIVILEGE = "42501";
    private static final UUID ORG_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID ORG_B = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    @Autowired
    DataSource apiDataSource;

    @BeforeEach
    void createProbeTableAsOwner() throws SQLException {
        try (Connection owner = connectAs(OWNER, OWNER_PASSWORD); Statement s = owner.createStatement()) {
            s.execute("DROP TABLE IF EXISTS fleetops.role_probe");
            s.execute("CREATE TABLE fleetops.role_probe (id int PRIMARY KEY, organization_id uuid NOT NULL)");
            s.execute("INSERT INTO fleetops.role_probe VALUES (1, '" + ORG_A + "'), (2, '" + ORG_B + "')");
            s.execute("ALTER TABLE fleetops.role_probe ENABLE ROW LEVEL SECURITY");
            s.execute("ALTER TABLE fleetops.role_probe FORCE ROW LEVEL SECURITY");
            s.execute("CREATE POLICY tenant_isolation ON fleetops.role_probe USING "
                    + "(organization_id = nullif(current_setting('app.org_id', true), '')::uuid)");
        }
    }

    @AfterEach
    void dropProbeTable() throws SQLException {
        try (Connection owner = connectAs(OWNER, OWNER_PASSWORD); Statement s = owner.createStatement()) {
            s.execute("DROP TABLE IF EXISTS fleetops.role_probe");
        }
    }

    @Test
    void CR13_apiConnectsAsAppRole() throws SQLException {
        try (Connection app = apiDataSource.getConnection()) {
            assertThat(single(app, "SELECT current_user")).isEqualTo(APP);
        }
    }

    @Test
    void CR13_noFleetOpsRoleIsSuperuserOrCanBypassRls() throws SQLException {
        try (Connection app = apiDataSource.getConnection()) {
            List<String> powerful = column(app, """
                    SELECT rolname FROM pg_roles
                    WHERE rolname IN ('fleetops_owner', 'fleetops_app', 'fleetops_readonly', 'fleetops_operator', 'fleetops_web')
                      AND (rolsuper OR rolbypassrls OR rolcreaterole OR rolcreatedb OR rolreplication)""");
            assertThat(powerful).isEmpty();
            assertThat(column(app, "SELECT rolname FROM pg_roles WHERE rolname LIKE 'fleetops\\_%' ORDER BY 1"))
                    .containsExactly(APP, "fleetops_operator", OWNER, READONLY, WEB);
        }
    }

    @Test
    void CR13_appRoleOwnsNoTableAndOwnerOwnsEveryTable() throws SQLException {
        try (Connection app = apiDataSource.getConnection()) {
            assertThat(column(app, """
                    SELECT c.relname FROM pg_class c JOIN pg_roles r ON r.oid = c.relowner
                    WHERE r.rolname IN ('fleetops_app', 'fleetops_readonly')""")).isEmpty();
            List<String> owners = column(app, """
                    SELECT DISTINCT r.rolname FROM pg_class c
                    JOIN pg_namespace n ON n.oid = c.relnamespace JOIN pg_roles r ON r.oid = c.relowner
                    WHERE n.nspname = 'fleetops'""");
            assertThat(owners).containsExactly(OWNER);
            assertThat(single(app, "SELECT nspowner::regrole::text FROM pg_namespace WHERE nspname = 'fleetops'"))
                    .isEqualTo(OWNER);
        }
    }

    @Test
    void CR13_migrationsRunAsOwnerAndAppCannotReadTheirHistory() throws SQLException {
        try (Connection owner = connectAs(OWNER, OWNER_PASSWORD)) {
            assertThat(column(owner, "SELECT DISTINCT installed_by FROM fleetops.flyway_schema_history"))
                    .containsExactly(OWNER);
        }
        try (Connection app = apiDataSource.getConnection()) {
            expectDenied(app, "SELECT * FROM fleetops.flyway_schema_history");
        }
    }

    @Test
    void CR13_appRoleCannotAlterTable() throws SQLException {
        try (Connection app = apiDataSource.getConnection()) {
            expectDenied(app, "ALTER TABLE fleetops.role_probe ADD COLUMN extra text");
            expectDenied(app, "ALTER TABLE fleetops.role_probe DISABLE ROW LEVEL SECURITY");
            expectDenied(app, "ALTER TABLE fleetops.role_probe NO FORCE ROW LEVEL SECURITY");
            expectDenied(app, "DROP POLICY tenant_isolation ON fleetops.role_probe");
        }
    }

    @Test
    void CR13_appRoleCannotDropOrTruncateTable() throws SQLException {
        try (Connection app = apiDataSource.getConnection()) {
            expectDenied(app, "DROP TABLE fleetops.role_probe");
            expectDenied(app, "TRUNCATE fleetops.role_probe");
        }
    }

    @Test
    void CR13_appRoleCannotCreateTablesAnywhere() throws SQLException {
        try (Connection app = apiDataSource.getConnection()) {
            expectDenied(app, "CREATE TABLE fleetops.sneaky (id int)");
            expectDenied(app, "CREATE TABLE public.sneaky (id int)");
            expectDenied(app, "CREATE TEMPORARY TABLE sneaky (id int)");
            expectDenied(app, "CREATE SCHEMA sneaky");
        }
    }

    @Test
    void CR13_appRoleCannotBypassRowLevelSecurity() throws SQLException {
        try (Connection app = apiDataSource.getConnection()) {
            // No tenant set: the policy denies everything.
            assertThat(single(app, "SELECT count(*) FROM fleetops.role_probe")).isEqualTo("0");
            // Turning row security off is refused instead of returning all rows.
            try (Statement s = app.createStatement()) {
                s.execute("SET row_security = off");
            }
            expectDenied(app, "SELECT count(*) FROM fleetops.role_probe");
            try (Statement s = app.createStatement()) {
                s.execute("RESET row_security");
            }
            // Becoming the owner is refused.
            expectDenied(app, "SET ROLE fleetops_owner");
        }
    }

    @Test
    void CR13_appRoleWorksOnlyInsideItsTenantThroughDefaultPrivileges() throws SQLException {
        try (Connection app = apiDataSource.getConnection()) {
            app.setAutoCommit(false);
            try {
                try (Statement s = app.createStatement()) {
                    s.execute("SELECT set_config('app.org_id', '" + ORG_A + "', true)");
                    s.execute("INSERT INTO fleetops.role_probe VALUES (3, '" + ORG_A + "')");
                }
                assertThat(column(app, "SELECT id::text FROM fleetops.role_probe ORDER BY id"))
                        .containsExactly("1", "3");
                expectDenied(app, "INSERT INTO fleetops.role_probe VALUES (4, '" + ORG_B + "')");
            } finally {
                app.rollback();
                app.setAutoCommit(true);
            }
        }
    }

    @Test
    void CR13_readonlyRoleCanReadButNotWrite() throws SQLException {
        // It can't log in (next test), so act as it from an administrator session.
        try (Connection admin = connectAsAdministrator(); Statement s = admin.createStatement()) {
            s.execute("SET ROLE " + READONLY);
            assertThat(single(admin, "SELECT count(*) FROM fleetops.role_probe")).isEqualTo("0");
            expectDenied(admin, "INSERT INTO fleetops.role_probe VALUES (5, '" + ORG_A + "')");
            expectDenied(admin, "DELETE FROM fleetops.role_probe");
            expectDenied(admin, "TRUNCATE fleetops.role_probe");
        }
    }

    @Test
    void CR13_readonlyRoleCannotLogInUntilReportingIsDesigned() {
        // Any role can choose its own app.org_id, so a login for reports would read every tenant.
        SQLException error = assertThrows(SQLException.class, () -> connectAs(READONLY, READONLY_PASSWORD).close());
        assertThat(error.getSQLState()).as(error.getMessage()).isEqualTo("28000");
    }

    @Test
    void CR13_appRoleCannotSetItsOwnDefaultTenant() throws SQLException {
        // A role-level default for app.org_id would make "no tenant set" see that tenant.
        try (Connection app = apiDataSource.getConnection()) {
            expectDenied(app, "ALTER ROLE fleetops_app SET app.org_id = '" + ORG_A + "'");
        }
        try (Connection admin = connectAsAdministrator()) {
            assertThat(column(admin, "SELECT setconfig::text FROM pg_db_role_setting s "
                    + "JOIN pg_roles r ON r.oid = s.setrole WHERE r.rolname = 'fleetops_app'"))
                    .allSatisfy(config -> assertThat(config).doesNotContain("app.org_id"));
        }
    }

    @Test
    void CR13_appRoleCannotCreateFunctionsOrChangeIdentity() throws SQLException {
        try (Connection app = apiDataSource.getConnection()) {
            expectDenied(app, "CREATE FUNCTION fleetops.sneaky() RETURNS int LANGUAGE sql AS 'SELECT 1'");
            expectDenied(app, "SET SESSION AUTHORIZATION fleetops_owner");
            assertThat(column(app, "SELECT roleid::regrole::text FROM pg_auth_members "
                    + "WHERE member = 'fleetops_app'::regrole")).isEmpty();
        }
    }

    @Test
    void CR13_newTablesGiveAppRowAccessOnly() throws SQLException {
        try (Connection app = apiDataSource.getConnection()) {
            assertThat(column(app, "SELECT privilege_type FROM information_schema.role_table_grants "
                    + "WHERE grantee = 'fleetops_app' AND table_schema = 'fleetops' AND table_name = 'role_probe' "
                    + "ORDER BY 1"))
                    .containsExactly("DELETE", "INSERT", "SELECT", "UPDATE");
        }
    }

    private static void expectDenied(Connection connection, String sql) {
        SQLException error = assertThrows(SQLException.class, () -> {
            try (Statement s = connection.createStatement()) {
                s.execute(sql);
            }
        }, "should be refused: " + sql);
        assertThat(error.getSQLState()).as("%s -> %s", sql, error.getMessage()).isEqualTo(INSUFFICIENT_PRIVILEGE);
    }

    private static String single(Connection connection, String sql) throws SQLException {
        List<String> values = column(connection, sql);
        assertThat(values).hasSize(1);
        return values.get(0);
    }

    private static List<String> column(Connection connection, String sql) throws SQLException {
        List<String> values = new ArrayList<>();
        try (Statement s = connection.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            while (rs.next()) {
                values.add(rs.getString(1));
            }
        }
        return values;
    }
}
