package ca.fleetops.platform.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import ca.fleetops.testsupport.PostgresIntegrationTest;

/**
 * ID-2 (#65), ADR-0018: the website's database login ({@code fleetops_web}) reaches its own session
 * table and nothing else: no business, tenant or membership table, no provisioning, no new objects.
 * The table's privileges and columns are checked too. Spring starts so Flyway creates the table.
 */
@SpringBootTest
class WebSessionRoleTest extends PostgresIntegrationTest {

    private static final String INSUFFICIENT_PRIVILEGE = "42501";

    @Test
    void SEC13_webRoleCanUseItsSessionTable() throws SQLException {
        String hash = sha256Hex(UUID.randomUUID().toString());
        try (Connection web = connectAs(WEB, WEB_PASSWORD)) {
            try (PreparedStatement insert = web.prepareStatement("""
                    INSERT INTO web_session.session (id_hash, issuer, user_sub, data, created_at, updated_at, expires_at)
                    VALUES (?, 'https://issuer.fleetops.test/', 'auth0|x', '\\x00'::bytea, now(), now(), now() + interval '1 hour')""")) {
                insert.setString(1, hash);
                assertThat(insert.executeUpdate()).isEqualTo(1);
            }
            try (Statement s = web.createStatement()) {
                assertThat(s.executeUpdate("UPDATE session SET updated_at = now() WHERE id_hash = '" + hash + "'")).isEqualTo(1);
                assertThat(s.executeUpdate("DELETE FROM session WHERE id_hash = '" + hash + "'")).isEqualTo(1);
            }
        }
    }

    @Test
    void SEC13_webRoleCannotReachBusinessOrTenantData() throws SQLException {
        try (Connection web = connectAs(WEB, WEB_PASSWORD); Statement s = web.createStatement()) {
            for (String sql : new String[] {
                    "SELECT * FROM fleetops.organization",
                    "SELECT * FROM fleetops.membership",
                    "SELECT * FROM fleetops.user_account",
                    "SELECT * FROM fleetops.external_identity",
                    "SELECT * FROM fleetops.provisioning_record",
                    "SELECT * FROM fleetops.flyway_schema_history",
                    "SELECT fleetops.provision_organization('x', 'X', 'https://i/', 'auth0|x', 'x@example.test', 'X')",
                    "SELECT fleetops.record_provisioning_failure('x', 'y')",
                    "SELECT fleetops.current_org_id()"}) {
                SQLException refused = assertThrows(SQLException.class, () -> s.execute(sql), sql);
                assertThat(refused.getSQLState()).as(sql).isEqualTo(INSUFFICIENT_PRIVILEGE);
            }
        }
    }

    @Test
    void SEC13_webRoleCannotCreateOrChangeAnything() throws SQLException {
        try (Connection web = connectAs(WEB, WEB_PASSWORD); Statement s = web.createStatement()) {
            for (String sql : new String[] {
                    "CREATE TABLE web_session.sneaky (id int)",
                    "CREATE TABLE public.sneaky (id int)",
                    "CREATE TEMPORARY TABLE sneaky (id int)",
                    "CREATE SCHEMA sneaky",
                    "ALTER TABLE web_session.session ADD COLUMN extra text",
                    "DROP TABLE web_session.session",
                    "TRUNCATE web_session.session",
                    "SET ROLE fleetops_owner",
                    "SET ROLE fleetops_app"}) {
                SQLException refused = assertThrows(SQLException.class, () -> s.execute(sql), sql);
                assertThat(refused.getSQLState()).as(sql).isEqualTo(INSUFFICIENT_PRIVILEGE);
            }
        }
    }

    @Test
    void SEC13_onlyTheWebRoleCanUseTheSessionTable() throws SQLException {
        try (Connection app = connectAs(APP, APP_PASSWORD); Statement s = app.createStatement()) {
            SQLException refused = assertThrows(SQLException.class, () -> s.execute("SELECT * FROM web_session.session"));
            assertThat(refused.getSQLState()).isEqualTo(INSUFFICIENT_PRIVILEGE);
        }
        try (Connection admin = connectAsAdministrator(); Statement s = admin.createStatement();
             ResultSet rs = s.executeQuery("""
                     SELECT string_agg(DISTINCT grantee, ',' ORDER BY grantee) FROM information_schema.role_table_grants
                     WHERE table_schema = 'web_session' AND table_name = 'session'
                       AND grantee NOT IN ('fleetops_owner')""")) {
            rs.next();
            assertThat(rs.getString(1)).isEqualTo("fleetops_web");
        }
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
