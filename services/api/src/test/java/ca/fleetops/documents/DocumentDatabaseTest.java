package ca.fleetops.documents;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import ca.fleetops.testsupport.PostgresIntegrationTest;

/**
 * WF-03 slice B (#91): the document record holds in the database itself, as the API's role
 * (V202612101100): one number per version, safe names and keys, never changed or deleted, one organization
 * only, and a blocked file recorded only for the caller's own load. Synthetic data only.
 */
@SpringBootTest
class DocumentDatabaseTest extends PostgresIntegrationTest {

    private UUID org;
    private UUID otherOrg;
    private UUID user;
    private UUID membership;

    @BeforeEach
    void twoSyntheticCarriers() throws SQLException {
        org = organization();
        otherOrg = organization();
        user = UUID.randomUUID();
        admin("INSERT INTO fleetops.user_account (id, email, display_name) VALUES (?, ?, 'Synthetic Person')", user, user + "@example.test");
        membership = UUID.randomUUID();
        admin("INSERT INTO fleetops.membership (id, organization_id, user_id) VALUES (?, ?, ?)", membership, org, user);
    }

    @Test
    void DOC04_eachVersionNumberOnceSafeNamesAndKeysOnly() throws SQLException {
        UUID load = load(org, membership);
        assertThat(sqlState(insert(load, 1, "pod.pdf", key(org, load)))).isNull();
        assertThat(sqlState(insert(load, 1, "pod.pdf", key(org, load)))).isEqualTo("23505");
        assertThat(sqlState(insert(load, 2, "../pod.pdf", key(org, load)))).isEqualTo("23514");
        assertThat(sqlState(insert(load, 2, "pod.pdf", "../../etc/passwd"))).isEqualTo("23514");
        assertThat(sqlState(insert(load, 2, "pod.pdf", key(org, load)))).isNull();
        assertThat(count("SELECT count(*) FROM fleetops.audit_event WHERE action = 'document.uploaded' AND organization_id = ?", org))
                .isEqualTo(2);
    }

    @Test
    void DOC04_theApiRoleCannotChangeOrDeleteADocument() throws SQLException {
        UUID load = load(org, membership);
        assertThat(sqlState(insert(load, 1, "pod.pdf", key(org, load)))).isNull();
        assertThat(sqlState("UPDATE fleetops.document SET file_name = 'other.pdf'")).isEqualTo("42501");
        assertThat(sqlState("DELETE FROM fleetops.document")).isEqualTo("42501");
    }

    @Test
    void SEC06_documentsAndBlockedUploadsStayInOneOrganization() throws SQLException {
        UUID otherMembership = UUID.randomUUID();
        admin("INSERT INTO fleetops.membership (id, organization_id, user_id) VALUES (?, ?, ?)", otherMembership, otherOrg, user);
        UUID otherLoad = load(otherOrg, otherMembership);
        admin("INSERT INTO fleetops.document (organization_id, load_id, document_type, version, content_type, size_bytes, sha256, "
                + "file_name, storage_key, uploaded_by_membership) VALUES (?, ?, 'pod', 1, 'application/pdf', 10, ?, 'pod.pdf', ?, ?)",
                otherOrg, otherLoad, "0".repeat(64), key(otherOrg, otherLoad), otherMembership);
        // The API's role, working in org, sees none of the other organization's documents and can't file one there.
        assertThat(sqlState("DO $$ BEGIN IF (SELECT count(*) FROM fleetops.document) <> 0 THEN RAISE EXCEPTION 'seen' USING ERRCODE = 'FO999'; "
                + "END IF; END $$")).isNull();
        assertThat(sqlState(insert(otherLoad, 2, "pod.pdf", key(otherOrg, otherLoad)))).isNotNull();
        // A blocked file is recorded for the caller's own load only.
        UUID load = load(org, membership);
        assertThat(sqlState("SELECT fleetops.record_blocked_upload('" + load + "')")).isNull();
        assertThat(sqlState("SELECT fleetops.record_blocked_upload('" + otherLoad + "')")).isEqualTo("FO404");
        assertThat(count("SELECT count(*) FROM fleetops.audit_event WHERE action = 'document.blocked' AND organization_id = ?", org))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM fleetops.audit_event WHERE action = 'document.blocked' AND organization_id = ?", otherOrg))
                .isZero();
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private String insert(UUID load, int version, String fileName, String key) {
        return ("INSERT INTO fleetops.document (organization_id, load_id, document_type, version, content_type, size_bytes, sha256, "
                + "file_name, storage_key, uploaded_by_membership) VALUES (fleetops.current_org_id(), '%s', 'pod', %d, 'application/pdf', 10, "
                + "'%s', '%s', '%s', '%s')").formatted(load, version, "a".repeat(64), fileName.replace("'", "''"), key, membership);
    }

    private static String key(UUID organization, UUID load) {
        return organization + "/" + load + "/" + UUID.randomUUID();
    }

    /** Runs one statement as the API role in org, in its own transaction; returns its SQLSTATE, or null when it committed. */
    private String sqlState(String sql) throws SQLException {
        try (Connection c = connectAs(APP, APP_PASSWORD)) {
            c.setAutoCommit(false);
            try (PreparedStatement s = c.prepareStatement("SELECT set_config('app.org_id', ?, true), set_config('app.user_id', ?, true)")) {
                s.setString(1, org.toString());
                s.setString(2, user.toString());
                s.executeQuery().close();
            }
            try (Statement st = c.createStatement()) {
                st.execute(sql);
                c.commit();
                return null;
            } catch (SQLException e) {
                return e.getSQLState();
            }
        }
    }

    private static UUID load(UUID organization, UUID creator) throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement("""
                WITH o AS (INSERT INTO fleetops.freight_order (organization_id, reference, created_by_membership)
                           VALUES (?, ?, ?) RETURNING organization_id, id),
                     l AS (INSERT INTO fleetops.freight_load (organization_id, order_id)
                           SELECT organization_id, id FROM o RETURNING organization_id, id)
                INSERT INTO fleetops.load_stop (organization_id, load_id, sequence, stop_type, location_label)
                SELECT l.organization_id, l.id, s.seq, s.kind, 'Synthetic place' FROM l,
                       (VALUES (1, 'pickup'), (2, 'delivery')) AS s (seq, kind)
                RETURNING load_id""")) {
            s.setObject(1, organization);
            s.setString(2, "DD-" + shortId());
            s.setObject(3, creator);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private static UUID organization() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "ddoc-" + shortId());
        return id;
    }

    private static long count(String sql, UUID param) throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setObject(1, param);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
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

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
