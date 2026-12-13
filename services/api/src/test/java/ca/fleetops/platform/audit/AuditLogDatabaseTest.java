package ca.fleetops.platform.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import ca.fleetops.testsupport.PostgresIntegrationTest;

/**
 * FND-16 (#20), SEC-08 in the database (V202612061000): append-only under normal database permissions,
 * insert-only for the API, no free text, refusals keep only a verified organization, operator actions
 * are recorded without their free-text reason, and nothing is recorded for a change that didn't commit.
 * Real PostgreSQL, real roles; expected results written by hand. Synthetic data only.
 */
@SpringBootTest
@ExtendWith(OutputCaptureExtension.class)
class AuditLogDatabaseTest extends PostgresIntegrationTest {

    private static final String DENIED = "42501";
    private static final String CHECK_FAILED = "23514";

    @Autowired
    AuditLog audit;

    @Test
    void SEC08_noRoleCanReadChangeOrDeleteAuditEvents() throws SQLException {
        Fixture f = fixture();
        // At least one row, so the row-level append-only trigger has something to refuse.
        audit.refusal(f.owner, f.org, "POST /api/v1/invitations", "not-allowed");
        try (Connection app = connectAs(APP, APP_PASSWORD)) {
            begin(app, f.org, f.owner);
            for (String sql : List.of(
                    "SELECT count(*) FROM fleetops.audit_event",
                    "UPDATE fleetops.audit_event SET action = 'request.refused'",
                    "DELETE FROM fleetops.audit_event",
                    "TRUNCATE fleetops.audit_event")) {
                assertState(app, sql, DENIED);
            }
            app.rollback();
            begin(app, f.org, f.owner);
            assertThatThrownBy(() -> execute(app, "ALTER TABLE fleetops.audit_event DISABLE TRIGGER refuse_audit_update_delete"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("owner");
            app.rollback();
        }
        for (String role : List.of(READONLY, WEB)) {
            try (Connection c = connectAsAdministrator()) {
                execute(c, "SET ROLE " + role);
                assertState(c, "SELECT count(*) FROM fleetops.audit_event", DENIED);
                assertState(c, "INSERT INTO fleetops.audit_event (actor_kind, action, outcome) VALUES ('system', 'session.signed_in', 'succeeded')",
                        DENIED);
            }
        }
        // Even the administrator can't edit, delete or empty it while the trigger is enabled.
        assertThat(actions(f.org)).containsExactly("request.refused");
        try (Connection c = connectAsAdministrator()) {
            for (String sql : List.of("UPDATE fleetops.audit_event SET action = 'request.refused'",
                    "DELETE FROM fleetops.audit_event", "TRUNCATE fleetops.audit_event")) {
                assertState(c, sql, "FO405");
            }
        }
    }

    @Test
    void SEC08_theApiAddsOnlyItsOwnRoleChangeEventsForTheCurrentOrganization() throws SQLException {
        Fixture f = fixture();
        UUID other = organization();
        String insert = "INSERT INTO fleetops.audit_event (organization_id, actor_kind, actor_user_id, action, outcome) VALUES (?, 'person', ?, ?, 'succeeded')";
        try (Connection app = connectAs(APP, APP_PASSWORD)) {
            begin(app, f.org, f.owner);
            update(app, insert, f.org, f.owner, "membership.roles_changed");
            app.commit();
            for (Object[] forged : new Object[][] {
                    { f.org, f.owner, "session.signed_in" },
                    { f.org, f.owner, "invitation.accepted" },
                    { other, f.owner, "membership.roles_changed" },
                    { f.org, f.dispatcher, "membership.roles_changed" } }) {
                begin(app, f.org, f.owner);
                assertThatThrownBy(() -> update(app, insert, forged)).isInstanceOf(SQLException.class)
                        .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo(DENIED));
                app.rollback();
            }
            // The owner's writer setting doesn't open the table to the API.
            begin(app, f.org, f.owner);
            execute(app, "SELECT set_config('app.audit_writer', 'on', true)");
            assertThatThrownBy(() -> update(app, insert, f.org, f.owner, "session.signed_in"))
                    .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo(DENIED));
            app.rollback();
        }
        assertThat(actions(f.org)).containsExactly("membership.roles_changed");
    }

    @Test
    void SEC08_onlyTheIntendedEntryPointsAreCallable() throws SQLException {
        List<String> found = new ArrayList<>();
        try (Connection c = connectAsAdministrator(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery("""
                SELECT p.oid::regprocedure::text, r.rolname
                FROM pg_proc p CROSS JOIN pg_roles r
                WHERE p.proname IN ('write_audit_event', 'record_refusal', 'record_session_event', 'audit_invitation',
                                    'audit_membership_end', 'audit_provisioning', 'audit_status_change', 'refuse_audit_changes',
                                    'audit_freight_order', 'audit_load_assignment', 'record_load_transition', 'audit_stop_event',
                                    'audit_document', 'record_blocked_upload', 'record_customer_revision', 'audit_order_customer',
                                    'check_customer_version', 'fill_order_terms', 'audit_order_terms',
                                    'check_charge_version', 'record_charge_event',
                                    'audit_billing_policy', 'suspend_self_approval_on_approver_change',
                                    'check_load_problem', 'record_load_problem_event',
                                    'hold_setter_from_history', 'check_work_ownership',
                                    'refuse_work_ownership_delete', 'record_work_ownership_event')
                  AND r.rolname IN ('fleetops_app', 'fleetops_readonly', 'fleetops_web', 'fleetops_operator')
                  AND has_function_privilege(r.oid, p.oid, 'EXECUTE')
                ORDER BY 1, 2""")) {
            while (rs.next()) {
                found.add(rs.getString(1).replaceAll("\\(.*", "") + " " + rs.getString(2));
            }
        }
        // WF-03 slice B: the API records a file the virus scan blocked (no document row exists for it).
        assertThat(found).containsExactly("fleetops.record_blocked_upload fleetops_app", "fleetops.record_refusal fleetops_app",
                "web_session.record_session_event fleetops_web");
    }

    @Test
    void SEC08_detailsHoldOnlyAllowedKeysAndShortCodes() throws SQLException {
        Fixture f = fixture();
        String insert = "INSERT INTO fleetops.audit_event (organization_id, actor_kind, actor_user_id, action, outcome, details) "
                + "VALUES (?, 'person', ?, 'membership.roles_changed', 'succeeded', ?::jsonb)";
        for (String details : List.of(
                "{\"code\": \"someone@example.test\"}",
                "{\"note\": \"hello\"}",
                "{\"code\": \"three words here\"}",
                "{\"code\": \"" + "x".repeat(81) + "\"}",
                "{\"to_roles\": [\"Owner Of Everything\"]}",
                "{\"sessions_ended\": 12345678}",
                "{\"code\": {\"nested\": \"x\"}}",
                "[\"not-an-object\"]")) {
            try (Connection app = connectAs(APP, APP_PASSWORD)) {
                begin(app, f.org, f.owner);
                assertThatThrownBy(() -> update(app, insert, f.org, f.owner, details)).as(details)
                        .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo(CHECK_FAILED));
                app.rollback();
            }
        }
    }

    @Test
    void SEC08_aRefusalKeepsTheOrganizationOnlyForAMember() throws SQLException {
        Fixture f = fixture();
        UUID foreign = organization();
        audit.refusal(f.dispatcher, f.org, "PATCH /api/v1/memberships/{id}/roles", "not-allowed");
        audit.refusal(f.dispatcher, foreign, "DELETE /api/v1/memberships/{id}", "not-found");
        List<String> rows = strings("""
                SELECT coalesce(organization_id::text, 'none') || ' ' || outcome || ' ' || (details ->> 'endpoint') || ' ' || (details ->> 'code')
                FROM fleetops.audit_event WHERE actor_user_id = ? AND action = 'request.refused' ORDER BY occurred_at""", f.dispatcher);
        assertThat(rows).containsExactly(
                f.org + " refused PATCH /api/v1/memberships/{id}/roles not-allowed",
                "none refused DELETE /api/v1/memberships/{id} not-found");
    }

    @Test
    void SEC08_aFailedAuditWriteIsLoggedForTheOperatorAndNeverThrown(CapturedOutput output) {
        // An unknown person can't be recorded (foreign key): the caller still continues.
        audit.refusal(UUID.randomUUID(), null, "POST /api/v1/invitations", "not-allowed");
        assertThat(output.getAll()).contains(AuditLog.WRITE_FAILED + " action=request.refused");
    }

    @Test
    void SEC08_operatorActionsAreRecordedWithoutTheFreeTextReason() throws SQLException {
        String slug = "au-" + UUID.randomUUID().toString().substring(0, 8);
        UUID org;
        try (Connection c = connectAsAdministrator()) {
            execute(c, "SET ROLE fleetops_operator");
            try (PreparedStatement p = c.prepareStatement(
                    "SELECT fleetops.provision_organization(?, 'Synthetic Carrier', 'https://issuer.fleetops.test/', ?, ?, 'Synthetic Owner')")) {
                p.setString(1, slug);
                p.setString(2, "auth0|" + slug);
                p.setString(3, slug + "@example.test");
                try (ResultSet rs = p.executeQuery()) {
                    rs.next();
                    org = rs.getObject(1, UUID.class);
                }
            }
            try (PreparedStatement p = c.prepareStatement(
                    "SELECT fleetops.set_organization_status(?, 'suspended', 'call ops@example.test about invoice 42')")) {
                p.setObject(1, org);
                p.executeQuery().close();
            }
        }
        assertThat(strings("""
                SELECT action || ' ' || actor_kind || ' ' || coalesce(actor_user_id::text, '-') || ' ' || (target_id = organization_id)
                FROM fleetops.audit_event WHERE organization_id = ? ORDER BY occurred_at""", org))
                .containsExactly("organization.provisioned operator - true", "organization.status_changed operator - true");
        String details = strings("SELECT details::text FROM fleetops.audit_event WHERE organization_id = ? AND action = 'organization.status_changed'", org).get(0);
        assertThat(details).contains("\"from_status\": \"active\"").contains("\"to_status\": \"suspended\"").contains("status_change_id")
                .doesNotContain("ops@").doesNotContain("invoice");
    }

    @Test
    void SEC08_aChangeThatDoesNotCommitLeavesNoAuditEvent() throws SQLException {
        Fixture f = fixture();
        try (Connection app = connectAs(APP, APP_PASSWORD)) {
            begin(app, f.org, f.owner);
            update(app, "INSERT INTO fleetops.invitation (organization_id, email, roles, token_hash, invited_by_membership, expires_at) "
                    + "VALUES (?, 'rollback@example.test', '{dispatcher}', ?, ?, now() + interval '1 day')",
                    f.org, "e".repeat(64), f.ownerMembership);
            update(app, "UPDATE fleetops.membership SET status = 'removed' WHERE id = ?", f.dispatcherMembership);
            app.rollback();
        }
        assertThat(actions(f.org)).isEmpty();
    }

    @Test
    void SEC08_removalAndLeavingAreToldApart() throws SQLException {
        Fixture f = fixture();
        UUID third = person();
        UUID thirdMembership = member(f.org, third, "dispatcher");
        try (Connection app = connectAs(APP, APP_PASSWORD)) {
            begin(app, f.org, f.owner);
            update(app, "UPDATE fleetops.membership SET status = 'removed' WHERE id = ?", f.dispatcherMembership);
            app.commit();
            begin(app, f.org, third);
            update(app, "UPDATE fleetops.membership SET status = 'removed' WHERE id = ?", thirdMembership);
            app.commit();
        }
        assertThat(strings("""
                SELECT action || ' ' || (actor_user_id = ?) FROM fleetops.audit_event
                WHERE organization_id = ? ORDER BY occurred_at""", f.owner, f.org))
                .containsExactly("membership.removed true", "membership.left false");
    }

    // ---- helpers ------------------------------------------------------------------------------

    private record Fixture(UUID org, UUID owner, UUID ownerMembership, UUID dispatcher, UUID dispatcherMembership) {
    }

    private static Fixture fixture() throws SQLException {
        UUID org = organization();
        UUID owner = person();
        UUID ownerMembership = member(org, owner, "owner");
        UUID dispatcher = person();
        UUID dispatcherMembership = member(org, dispatcher, "dispatcher");
        return new Fixture(org, owner, ownerMembership, dispatcher, dispatcherMembership);
    }

    private static List<String> actions(UUID org) throws SQLException {
        return strings("SELECT action FROM fleetops.audit_event WHERE organization_id = ? ORDER BY occurred_at", org);
    }

    private static List<String> strings(String sql, Object... params) throws SQLException {
        List<String> found = new ArrayList<>();
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                s.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    found.add(rs.getString(1));
                }
            }
        }
        return found;
    }

    private static void assertState(Connection c, String sql, String state) {
        assertThatThrownBy(() -> execute(c, sql)).as(sql).isInstanceOf(SQLException.class)
                .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo(state));
    }

    private static void begin(Connection c, UUID org, UUID user) throws SQLException {
        c.setAutoCommit(false);
        try (PreparedStatement s = c.prepareStatement("SELECT set_config('app.org_id', ?, true), set_config('app.user_id', ?, true)")) {
            s.setString(1, org.toString());
            s.setString(2, user.toString());
            s.executeQuery().close();
        }
    }

    private static void execute(Connection c, String sql) throws SQLException {
        boolean manual = !c.getAutoCommit();
        try (Statement s = c.createStatement()) {
            if (manual) {
                s.execute("SAVEPOINT attempt");
            }
            try {
                s.execute(sql);
            } catch (SQLException e) {
                if (manual) {
                    s.execute("ROLLBACK TO SAVEPOINT attempt");
                }
                throw e;
            }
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

    private static UUID organization() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "al-" + id.toString().substring(0, 8));
        return id;
    }

    private static UUID person() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.user_account (id, email, display_name) VALUES (?, ?, 'Synthetic Person')", id, id + "@example.test");
        return id;
    }

    private static UUID member(UUID org, UUID user, String role) throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.membership (id, organization_id, user_id) VALUES (?, ?, ?)", id, org, user);
        admin("INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, ?)", org, id, role);
        return id;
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
