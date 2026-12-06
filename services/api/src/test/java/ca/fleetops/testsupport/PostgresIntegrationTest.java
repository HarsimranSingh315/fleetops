package ca.fleetops.testsupport;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Base class for tests that need the real database (ADR-015).
 *
 * <p>Starts one PostgreSQL container for the whole test run, creates the FleetOps roles and schema
 * with the same {@code db/bootstrap/roles.sql} that {@code make up} uses, and points the API at it
 * the way production does (ADR-004, CR-13): the API's connection pool logs in as
 * {@code fleetops_app}; Flyway migrations log in as {@code fleetops_owner}. The container's own
 * superuser is used only here, to create the roles.
 */
public abstract class PostgresIntegrationTest {

    public static final String OWNER = "fleetops_owner";
    public static final String APP = "fleetops_app";
    public static final String READONLY = "fleetops_readonly";
    public static final String WEB = "fleetops_web";

    protected static final String OWNER_PASSWORD = "owner-test-only";
    protected static final String APP_PASSWORD = "app-test-only";
    protected static final String READONLY_PASSWORD = "readonly-test-only";
    protected static final String WEB_PASSWORD = "web-test-only";

    // Same major version locally (compose), in CI and in tests; see ADR-0002.
    // Every Spring test context keeps its own connection pool and the context cache keeps contexts alive,
    // so the test database allows more connections than PostgreSQL's default 100 (FND-17: one more
    // context crossed it). fsync=off is the container's own default, kept when the command is replaced.
    protected static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine")
            .withCommand("postgres", "-c", "fsync=off", "-c", "max_connections=200");

    static {
        POSTGRES.start();
        createRolesAsAdministrator();
    }

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> APP);
        registry.add("spring.datasource.password", () -> APP_PASSWORD);
        registry.add("spring.flyway.user", () -> OWNER);
        registry.add("spring.flyway.password", () -> OWNER_PASSWORD);
        // Small pools per test context (see above); no test needs more than a few connections at once.
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "5");
        registry.add("spring.datasource.hikari.minimum-idle", () -> "1");
    }

    /** A new connection as the container's superuser: only for checks a FleetOps role can't make. */
    protected static Connection connectAsAdministrator() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    /** A new connection to the test database as one of the FleetOps roles. Close it after use. */
    protected static Connection connectAs(String role, String password) throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), role, password);
    }

    private static void createRolesAsAdministrator() {
        try (InputStream in = PostgresIntegrationTest.class.getResourceAsStream("/db/bootstrap/roles.sql");
             Connection admin = DriverManager.getConnection(
                     POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = admin.createStatement()) {
            if (in == null) {
                throw new IllegalStateException("db/bootstrap/roles.sql is missing from the classpath");
            }
            statement.execute(new String(in.readAllBytes(), UTF_8));
            statement.execute("ALTER ROLE " + OWNER + " PASSWORD '" + OWNER_PASSWORD + "'");
            statement.execute("ALTER ROLE " + APP + " PASSWORD '" + APP_PASSWORD + "'");
            statement.execute("ALTER ROLE " + READONLY + " PASSWORD '" + READONLY_PASSWORD + "'");
            statement.execute("ALTER ROLE " + WEB + " PASSWORD '" + WEB_PASSWORD + "'");
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("Could not create the FleetOps database roles", e);
        }
    }
}
