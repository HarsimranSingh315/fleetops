package ca.fleetops.platform.membership;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import ca.fleetops.platform.membership.application.MemberService;
import ca.fleetops.platform.membership.application.MembershipProblem;
import ca.fleetops.platform.tenancy.application.MembershipGate;
import ca.fleetops.platform.tenancy.application.TenantAccessDenied;
import ca.fleetops.platform.tenancy.domain.TenantId;
import ca.fleetops.platform.tenancy.domain.UserId;
import ca.fleetops.testsupport.PostgresIntegrationTest;

/**
 * ID-3a (#17), PLT-04 at the database: who may use invitations, and what happens when people act at the
 * same moment. Real PostgreSQL, real roles, separate connections. Synthetic data only.
 */
@SpringBootTest
class InvitationDatabaseTest extends PostgresIntegrationTest {

    private static final String ISSUER = "https://issuer.fleetops.test/";
    private static final String NOT_VALID = "FO404";
    private static final String LAST_OWNER = "FO409";

    @Autowired
    MembershipGate gate;

    @Autowired
    MemberService members;

    @Test
    void PLT04_onlyTheApiRoleCanAcceptAndNobodyDeletesInvitations() throws SQLException {
        String call = "SELECT fleetops.accept_invitation('" + "0".repeat(64) + "', 'i', 's', 'e@example.test', 'n')";
        try (Connection admin = connectAsAdministrator(); Statement s = admin.createStatement()) {
            s.execute("SET ROLE " + READONLY);
            assertThat(assertThrows(SQLException.class, () -> s.execute(call)).getSQLState()).isEqualTo("42501");
        }
        try (Connection web = connectAs(WEB, WEB_PASSWORD); Statement s = web.createStatement()) {
            assertThat(assertThrows(SQLException.class, () -> s.execute(call)).getSQLState()).isEqualTo("42501");
            assertThat(assertThrows(SQLException.class, () -> s.execute("SELECT * FROM fleetops.invitation")).getSQLState())
                    .isEqualTo("42501");
        }
        try (Connection app = connectAs(APP, APP_PASSWORD); Statement s = app.createStatement()) {
            // The API role may call it (an unknown token is simply not valid) ...
            assertThat(assertThrows(SQLException.class, () -> s.execute(call)).getSQLState()).isEqualTo(NOT_VALID);
            // ... but never delete invitations, and without a tenant it sees none.
            assertThat(assertThrows(SQLException.class, () -> s.execute("DELETE FROM fleetops.invitation")).getSQLState())
                    .isEqualTo("42501");
            try (ResultSet rs = s.executeQuery("SELECT count(*) FROM fleetops.invitation")) {
                rs.next();
                assertThat(rs.getInt(1)).isZero();
            }
        }
    }

    @Test
    void PLT04_concurrentAcceptanceOfOneTokenCreatesExactlyOneMembership() throws Exception {
        UUID org = organization();
        UUID owner = member(org, person("auth0|" + shortId()), "owner");
        String email = "race-" + shortId() + "@example.test";
        String hash = sha256("token-" + shortId());
        admin("INSERT INTO fleetops.invitation (organization_id, email, roles, token_hash, invited_by_membership, expires_at) "
                + "VALUES (?, ?, '{dispatcher}', ?, ?, now() + interval '1 day')", org, email, hash, owner);

        int people = 6;
        CyclicBarrier start = new CyclicBarrier(people);
        ExecutorService pool = Executors.newFixedThreadPool(people);
        List<Future<String>> outcomes = new ArrayList<>();
        for (int i = 0; i < people; i++) {
            String subject = "auth0|racer-" + i + "-" + shortId();
            outcomes.add(pool.submit(() -> {
                try (Connection app = connectAs(APP, APP_PASSWORD);
                     PreparedStatement s = app.prepareStatement("SELECT fleetops.accept_invitation(?, ?, ?, ?, 'Racer')")) {
                    s.setString(1, hash);
                    s.setString(2, ISSUER);
                    s.setString(3, subject);
                    s.setString(4, email);
                    start.await(10, TimeUnit.SECONDS);
                    s.execute();
                    return "accepted";
                } catch (SQLException e) {
                    return e.getSQLState();
                }
            }));
        }
        List<String> results = new ArrayList<>();
        for (Future<String> outcome : outcomes) {
            results.add(outcome.get(30, TimeUnit.SECONDS));
        }
        pool.shutdown();
        assertThat(results).filteredOn("accepted"::equals).hasSize(1);
        assertThat(results).filteredOn(r -> !"accepted".equals(r)).containsOnly(NOT_VALID);
        assertThat(count("SELECT count(*) FROM fleetops.membership WHERE organization_id = ?", org)).isEqualTo(2);
    }

    @Test
    void PLT04_twoOwnersDemotingEachOtherAtTheSameTimeLeaveOneOwner() throws Exception {
        UUID org = organization();
        UUID first = member(org, person("auth0|" + shortId()), "owner");
        UUID second = member(org, person("auth0|" + shortId()), "owner");
        String demote = "DELETE FROM fleetops.membership_role WHERE organization_id = ? AND membership_id = ? AND role = 'owner'";
        try (Connection a = connectAs(APP, APP_PASSWORD); Connection b = connectAs(APP, APP_PASSWORD)) {
            inTenant(a, org);
            inTenant(b, org);
            update(a, demote, org, second);
            // b now waits for a's transaction: owner changes in one organization are serialized.
            ExecutorService pool = Executors.newSingleThreadExecutor();
            Future<String> other = pool.submit(() -> {
                try {
                    update(b, demote, org, first);
                    b.commit();
                    return "committed";
                } catch (SQLException e) {
                    b.rollback();
                    return e.getSQLState();
                }
            });
            Thread.sleep(300);
            assertThat(other.isDone()).as("the second change waits for the first").isFalse();
            a.commit();
            assertThat(other.get(10, TimeUnit.SECONDS)).isEqualTo(LAST_OWNER);
            pool.shutdown();
        }
        assertThat(activeOwners(org)).isEqualTo(1);
    }

    @Test
    void PLT04_twoOwnersRemovingEachOtherThroughTheApiLeaveOneOwner() throws Exception {
        for (int round = 0; round < 5; round++) {
            UUID org = organization();
            UUID userA = person("auth0|" + shortId());
            UUID userB = person("auth0|" + shortId());
            UUID a = member(org, userA, "owner");
            UUID b = member(org, userB, "owner");
            CyclicBarrier start = new CyclicBarrier(2);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            Future<String> first = pool.submit(removeAs(userA, org, b, start));
            Future<String> second = pool.submit(removeAs(userB, org, a, start));
            List<String> results = List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));
            pool.shutdown();
            // One removal wins; the other is refused (last owner), or finds its own access already gone.
            assertThat(results).filteredOn("removed"::equals).hasSize(1);
            assertThat(results).filteredOn(r -> !"removed".equals(r)).allMatch(r -> r.equals("LAST_OWNER") || r.equals("denied"));
            assertThat(activeOwners(org)).as("round %d", round).isEqualTo(1);
        }
    }

    private Callable<String> removeAs(UUID user, UUID org, UUID target, CyclicBarrier start) {
        return () -> {
            start.await(10, TimeUnit.SECONDS);
            try {
                gate.asMember(new UserId(user), new TenantId(org), () -> {
                    members.remove(target);
                    return null;
                });
                return "removed";
            } catch (MembershipProblem e) {
                return e.kind().name();
            } catch (RuntimeException e) {
                // A retried removal can find the caller's own membership already removed (CR-28 recheck).
                try {
                    TenantAccessDenied.rethrowIfCause(e);
                } catch (TenantAccessDenied denied) {
                    return "denied";
                }
                throw e;
            }
        };
    }

    // ---- helpers ------------------------------------------------------------------------------

    private static void inTenant(Connection c, UUID org) throws SQLException {
        c.setAutoCommit(false);
        try (PreparedStatement s = c.prepareStatement("SELECT set_config('app.org_id', ?, true)")) {
            s.setString(1, org.toString());
            s.execute();
        }
    }

    private static int update(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement s = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                s.setObject(i + 1, params[i]);
            }
            return s.executeUpdate();
        }
    }

    private static int activeOwners(UUID org) throws SQLException {
        return count("SELECT count(*) FROM fleetops.membership m JOIN fleetops.membership_role r "
                + "ON r.organization_id = m.organization_id AND r.membership_id = m.id "
                + "WHERE m.organization_id = ? AND m.status = 'active' AND r.role = 'owner'", org);
    }

    private static int count(String sql, Object... params) throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                s.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private static UUID organization() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "db-" + shortId());
        return id;
    }

    private static UUID person(String subject) throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.user_account (id, email, display_name) VALUES (?, ?, 'Synthetic Person')",
                id, subject.replace("|", "-") + "@example.test");
        admin("INSERT INTO fleetops.external_identity (issuer, subject, user_id) VALUES (?, ?, ?)", ISSUER, subject, id);
        return id;
    }

    private static UUID member(UUID org, UUID user, String... roles) throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.membership (id, organization_id, user_id) VALUES (?, ?, ?)", id, org, user);
        for (String role : roles) {
            admin("INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, ?)", org, id, role);
        }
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

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
