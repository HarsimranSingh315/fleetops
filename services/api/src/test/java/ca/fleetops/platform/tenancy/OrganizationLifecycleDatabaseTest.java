package ca.fleetops.platform.tenancy;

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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.platform.tenancy.application.MembershipGate;
import ca.fleetops.platform.tenancy.application.TenantJobs;
import ca.fleetops.platform.tenancy.domain.TenantId;
import ca.fleetops.platform.tenancy.domain.UserId;
import ca.fleetops.testsupport.PostgresIntegrationTest;

/**
 * FND-14 (#18), PLT-05 in the database (V202612060900): only the operator changes an organization's
 * status, every change is recorded with its reason, closed is final, every tenant table refuses writes
 * while the organization isn't active, and a suspension never races a running request. Real PostgreSQL,
 * real roles. Synthetic data only.
 */
@SpringBootTest
class OrganizationLifecycleDatabaseTest extends PostgresIntegrationTest {

    /**
     * Records that must stay writable whatever the status: the operator's own records, and the audit log
     * (FND-16), which records refusals in suspended organizations too.
     */
    private static final List<String> EXEMPT = List.of("fleetops.organization_status_change", "fleetops.provisioning_record",
            "fleetops.audit_event");

    @Autowired
    MembershipGate gate;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TenantJobs jobs;

    @Test
    void PLT05_onlyTheOperatorCanChangeAnOrganizationsStatus() throws SQLException {
        UUID org = organization();
        // The read-only role can't log in (#50), so every role is tried through the administrator's SET ROLE.
        for (String role : List.of(APP, WEB, READONLY)) {
            try (Connection c = connectAsAdministrator()) {
                try (Statement s = c.createStatement()) {
                    s.execute("SET ROLE " + role);
                }
                try (PreparedStatement s = c.prepareStatement("SELECT fleetops.set_organization_status(?, 'suspended', 'synthetic')")) {
                    s.setObject(1, org);
                    assertThatThrownBy(s::executeQuery).as(role).isInstanceOf(SQLException.class)
                            .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("42501"));
                }
            }
        }
        assertThat(status(org)).isEqualTo("active");
    }

    @Test
    void PLT05_everyChangeIsRecordedWithItsReasonAndClosedIsFinal() throws SQLException {
        UUID org = organization();
        assertThat(setStatus(org, "suspended", "synthetic: unpaid invoice")).isEqualTo("active");
        assertThat(setStatus(org, "active", "synthetic: paid")).isEqualTo("suspended");
        assertThat(setStatus(org, "closed", "synthetic: contract ended")).isEqualTo("active");

        assertThatThrownBy(() -> setStatus(org, "active", "synthetic: reopen")).hasMessageContaining("closed");
        assertThatThrownBy(() -> setStatus(org, "closed", "synthetic: again")).hasMessageContaining("closed");
        assertThatThrownBy(() -> setStatus(organization(), "suspended", "  ")).isInstanceOf(SQLException.class);
        assertThatThrownBy(() -> setStatus(organization(), "active", "synthetic: same")).hasMessageContaining("already active");
        assertThatThrownBy(() -> setStatus(organization(), "paused", "synthetic")).isInstanceOf(SQLException.class);
        assertThatThrownBy(() -> setStatus(UUID.randomUUID(), "suspended", "synthetic")).isInstanceOf(SQLException.class);

        List<String> history = new ArrayList<>();
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(
                "SELECT from_status || '>' || to_status || ':' || reason FROM fleetops.organization_status_change "
                        + "WHERE organization_id = ? ORDER BY changed_at, id")) {
            s.setObject(1, org);
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    history.add(rs.getString(1));
                }
            }
        }
        assertThat(history).containsExactlyInAnyOrder("active>suspended:synthetic: unpaid invoice",
                "suspended>active:synthetic: paid", "active>closed:synthetic: contract ended");
        assertThat(status(org)).isEqualTo("closed");
    }

    @Test
    void PLT05_theApplicationCannotReadOrWriteTheHistory() throws SQLException {
        try (Connection c = connectAs(APP, APP_PASSWORD); Statement s = c.createStatement()) {
            assertThatThrownBy(() -> s.executeQuery("SELECT count(*) FROM fleetops.organization_status_change"))
                    .isInstanceOf(SQLException.class);
        }
    }

    @Test
    void PLT05_everyTenantTableRefusesWritesUnlessTheOrganizationIsActive() throws SQLException {
        List<String> missing = new ArrayList<>();
        try (Connection c = connectAsAdministrator(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery("""
                SELECT c.table_schema || '.' || c.table_name,
                       EXISTS (SELECT 1 FROM pg_trigger t
                               JOIN pg_class k ON k.oid = t.tgrelid JOIN pg_namespace n ON n.oid = k.relnamespace
                               WHERE n.nspname = c.table_schema AND k.relname = c.table_name
                                 AND t.tgname = 'aa_refuse_writes_unless_active' AND NOT t.tgisinternal)
                FROM information_schema.columns c
                JOIN information_schema.tables t USING (table_schema, table_name)
                WHERE c.column_name = 'organization_id' AND t.table_type = 'BASE TABLE'
                  AND c.table_schema NOT IN ('pg_catalog', 'information_schema')""")) {
            while (rs.next()) {
                if (!EXEMPT.contains(rs.getString(1)) && !rs.getBoolean(2)) {
                    missing.add(rs.getString(1));
                }
            }
        }
        assertThat(missing).as("tenant tables without the read-only trigger (add it, or list the table as exempt)").isEmpty();
    }

    @Test
    void PLT05_suspendedOrganizationRefusesEveryWriteInTheDatabase() throws SQLException {
        UUID org = organization();
        UUID owner = person();
        UUID membership = member(org, owner, "owner");
        UUID dispatcher = person();
        UUID dispatcherMembership = member(org, dispatcher, "dispatcher");
        setStatus(org, "suspended", "synthetic");

        String[] writes = {
            "INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES ('" + org + "', '"
                    + dispatcherMembership + "', 'manager')",
            "UPDATE fleetops.membership SET status = 'removed' WHERE id = '" + dispatcherMembership + "'",
            "DELETE FROM fleetops.membership_role WHERE membership_id = '" + dispatcherMembership + "'",
            "INSERT INTO fleetops.invitation (organization_id, email, roles, token_hash, invited_by_membership, expires_at) VALUES ('"
                    + org + "', 'x@example.test', '{dispatcher}', '" + "a".repeat(64) + "', '" + membership
                    + "', now() + interval '1 day')",
        };
        for (String write : writes) {
            try (Connection c = connectAs(APP, APP_PASSWORD)) {
                begin(c, org, owner);
                try (Statement s = c.createStatement()) {
                    assertThatThrownBy(() -> s.execute(write)).as(write).isInstanceOf(SQLException.class)
                            .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("FO423"));
                }
                c.rollback();
            }
        }
        // Reads still work.
        try (Connection c = connectAs(APP, APP_PASSWORD)) {
            begin(c, org, dispatcher);
            try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT count(*) FROM fleetops.membership")) {
                rs.next();
                assertThat(rs.getLong(1)).isEqualTo(2);
            }
            c.rollback();
        }
    }

    /**
     * A running request holds its organization row (CR-28 recheck, now {@code FOR SHARE OF m, o}). A
     * suspension waits for it; the request's write commits; the next request's write is refused.
     */
    @Test
    void PLT05_closedOrganizationRefusesWritesWithItsOwnCode() throws SQLException {
        UUID org = organization();
        UUID owner = person();
        UUID membership = member(org, owner, "owner");
        setStatus(org, "closed", "synthetic");
        try (Connection c = connectAs(APP, APP_PASSWORD)) {
            begin(c, org, owner);
            try (Statement s = c.createStatement()) {
                assertThatThrownBy(() -> s.execute("UPDATE fleetops.membership SET status = 'removed' WHERE id = '" + membership + "'"))
                        .isInstanceOf(SQLException.class)
                        .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("FO410"));
            }
            c.rollback();
        }
    }

    @Test
    void PLT05_suspensionWaitsForARunningRequestAndRefusesTheNextWrite() throws Exception {
        UUID org = organization();
        UUID owner = person();
        member(org, owner, "owner");
        UUID dispatcherMembership = member(org, person(), "dispatcher");

        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<?> request = pool.submit(() -> gate.asMember(new UserId(owner), new TenantId(org), () ->
                transactions.execute(s -> {
                    inside.countDown();
                    await(release);
                    jdbc.update("INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, 'manager')",
                            org, dispatcherMembership);
                    return null;
                })));
        assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue();
        Future<String> suspension = pool.submit(() -> setStatus(org, "suspended", "synthetic: during a request"));
        Thread.sleep(400);
        assertThat(suspension.isDone()).as("the suspension waits for the running request").isFalse();
        release.countDown();
        request.get(10, TimeUnit.SECONDS);
        assertThat(suspension.get(10, TimeUnit.SECONDS)).isEqualTo("active");
        pool.shutdown();

        assertThat(roles(dispatcherMembership)).containsExactly("dispatcher", "manager");
        assertThatThrownBy(() -> gate.asMember(new UserId(owner), new TenantId(org), () -> transactions.execute(s ->
                jdbc.update("DELETE FROM fleetops.membership_role WHERE membership_id = ? AND role = 'manager'", dispatcherMembership))))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("FO423"));
        assertThat(roles(dispatcherMembership)).containsExactly("dispatcher", "manager");
    }

    @Test
    void PLT05_tenantJobsRunOnlyForActiveOrganizations() throws SQLException {
        UUID active = organization();
        UUID suspended = organization();
        setStatus(suspended, "suspended", "synthetic");
        UUID closed = organization();
        setStatus(closed, "closed", "synthetic");
        AtomicInteger runs = new AtomicInteger();

        assertThat(jobs.runIfActive(new TenantId(active), "synthetic-job", runs::incrementAndGet)).isTrue();
        assertThat(jobs.runIfActive(new TenantId(suspended), "synthetic-job", runs::incrementAndGet)).isFalse();
        assertThat(jobs.runIfActive(new TenantId(closed), "synthetic-job", runs::incrementAndGet)).isFalse();
        assertThat(jobs.runIfActive(new TenantId(UUID.randomUUID()), "synthetic-job", runs::incrementAndGet)).isFalse();
        assertThat(runs.get()).isEqualTo(1);
    }

    // ---- helpers ------------------------------------------------------------------------------

    /** As the operator script does: an operator login acting as fleetops_operator. Returns the previous status. */
    private static String setStatus(UUID org, String status, String reason) throws SQLException {
        try (Connection c = connectAsAdministrator()) {
            try (Statement s = c.createStatement()) {
                s.execute("SET ROLE fleetops_operator");
            }
            try (PreparedStatement p = c.prepareStatement("SELECT fleetops.set_organization_status(?, ?, ?)")) {
                p.setObject(1, org);
                p.setString(2, status);
                p.setString(3, reason);
                try (ResultSet rs = p.executeQuery()) {
                    rs.next();
                    return rs.getString(1);
                }
            }
        }
    }

    private static String status(UUID org) throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(
                "SELECT status FROM fleetops.organization WHERE id = ?")) {
            s.setObject(1, org);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    private static List<String> roles(UUID membership) throws SQLException {
        List<String> roles = new ArrayList<>();
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(
                "SELECT role FROM fleetops.membership_role WHERE membership_id = ? ORDER BY role")) {
            s.setObject(1, membership);
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    roles.add(rs.getString(1));
                }
            }
        }
        return roles;
    }

    private static void begin(Connection c, UUID org, UUID user) throws SQLException {
        c.setAutoCommit(false);
        try (PreparedStatement s = c.prepareStatement("SELECT set_config('app.org_id', ?, true), set_config('app.user_id', ?, true)")) {
            s.setString(1, org.toString());
            s.setString(2, user.toString());
            s.executeQuery().close();
        }
    }

    private static UUID organization() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "ld-" + shortId());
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

    private static String sqlState(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
