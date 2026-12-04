package ca.fleetops.platform.tenancy.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.platform.tenancy.domain.ExternalIdentity;
import ca.fleetops.platform.tenancy.domain.TenantId;
import ca.fleetops.platform.tenancy.domain.UserId;
import ca.fleetops.testsupport.PostgresIntegrationTest;

/**
 * ID-1 (#60): membership is re-checked inside every business transaction, so a concurrent revocation
 * can't slip through (CR-28); nested calls can't change person or organization; identity lookups never
 * leak across pooled connections (SEC-02); the bootstrap function is operator-only. Same two-connection
 * pool as {@link TenantContextTest}. Synthetic data only.
 */
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=2")
class MembershipRecheckTest extends PostgresIntegrationTest {

    private static final String ISSUER = "https://issuer.fleetops.test/";

    @Autowired
    MembershipGate gate;

    @Autowired
    IdentityResolver identities;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TransactionTemplate transactions;

    private TenantId org;
    private UserId member;
    private UUID membership;

    @BeforeEach
    void syntheticCarrier() throws SQLException {
        org = new TenantId(UUID.randomUUID());
        member = new UserId(UUID.randomUUID());
        membership = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')",
                org.value(), "carrier-" + org.value().toString().substring(0, 8));
        admin("INSERT INTO fleetops.user_account (id, email, display_name) VALUES (?, ?, 'Synthetic Person')",
                member.value(), member.value() + "@example.test");
        admin("INSERT INTO fleetops.membership (id, organization_id, user_id) VALUES (?, ?, ?)",
                membership, org.value(), member.value());
    }

    @Test
    void CR28_revocationCommittedBeforeATransactionIsRefused() throws SQLException {
        gate.asMember(member, org, () -> {
            try {
                admin("UPDATE fleetops.membership SET status = 'removed' WHERE id = ?", membership);
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
            // The request was let in, but its next transaction sees the revocation and refuses.
            Exception e = assertThrows(Exception.class, () -> transactions.execute(s ->
                    jdbc.update("UPDATE fleetops.organization SET name = 'Changed' WHERE id = ?", org.value())));
            assertThrows(TenantAccessDenied.class, () -> TenantAccessDenied.rethrowIfCause(e));
            return null;
        });
        assertThat(nameOf(org)).isEqualTo("Synthetic Carrier");
    }

    @Test
    void CR28_revocationWaitsForARunningTransaction() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(1)) {
            Future<?> work = pool.submit(() -> gate.asMember(member, org, () -> transactions.execute(s -> {
                inside.countDown();
                await(release);
                return jdbc.update("UPDATE fleetops.organization SET name = 'Done before revocation' WHERE id = ?", org.value());
            })));
            assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue();
            // While that transaction holds its share lock, a revocation can't commit.
            SQLException blocked = assertThrows(SQLException.class, () -> revokeWithin("300ms"));
            assertThat(blocked.getSQLState()).isEqualTo("55P03");
            release.countDown();
            work.get(10, TimeUnit.SECONDS);
        }
        revokeWithin("5s");
        assertThat(nameOf(org)).isEqualTo("Done before revocation");
        assertThrows(TenantAccessDenied.class, () -> gate.asMember(member, org, () -> "refused now"));
    }

    @Test
    void CR28_nestedCallsCannotChangeThePerson() {
        UserId other = new UserId(UUID.randomUUID());
        assertThrows(IllegalStateException.class, () -> gate.asPerson(member, () -> gate.asPerson(other, () -> "x")));
        assertThrows(IllegalStateException.class, () -> gate.asMember(member, org, () -> gate.asPerson(other, () -> "x")));
        assertThrows(IllegalStateException.class, () -> gate.asMember(member, org, () ->
                identities.activeUser(new ExternalIdentity(ISSUER, "auth0|any"))));
        assertThat(TenantContext.current()).isEqualTo(TenantContext.Current.NONE);
    }

    @Test
    void SEC02_identityLookupsDoNotLeakAcrossPooledConnections() throws Exception {
        UserId first = new UserId(UUID.randomUUID());
        UserId second = new UserId(UUID.randomUUID());
        identity(first, "auth0|first-" + first.value());
        identity(second, "auth0|second-" + second.value());
        ExternalIdentity a = new ExternalIdentity(ISSUER, "auth0|first-" + first.value());
        ExternalIdentity b = new ExternalIdentity(ISSUER, "auth0|second-" + second.value());
        ExternalIdentity unknown = new ExternalIdentity(ISSUER, "auth0|nobody");
        Queue<String> problems = new ConcurrentLinkedQueue<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            List<Future<?>> done = new java.util.ArrayList<>();
            for (int i = 0; i < 300; i++) {
                int n = i;
                done.add(pool.submit(() -> {
                    Optional<UserId> expected = switch (n % 3) {
                        case 0 -> Optional.of(first);
                        case 1 -> Optional.of(second);
                        default -> Optional.empty();
                    };
                    ExternalIdentity asked = n % 3 == 0 ? a : n % 3 == 1 ? b : unknown;
                    Optional<UserId> got = identities.activeUser(asked);
                    if (!got.equals(expected)) {
                        problems.add("lookup " + n + " expected " + expected + " got " + got);
                    }
                }));
            }
            for (Future<?> f : done) {
                f.get();
            }
        }
        assertThat(problems).isEmpty();
        // Outside a lookup, no identity row is visible at all.
        Long visible = transactions.execute(s -> jdbc.queryForObject("SELECT count(*) FROM fleetops.external_identity", Long.class));
        assertThat(visible).isZero();
    }

    @Test
    void CR28_bootstrapFunctionIsOperatorOnly() throws SQLException {
        String slug = "boot-" + UUID.randomUUID().toString().substring(0, 8);
        String args = "('" + slug + "', 'Synthetic Carrier', '" + slug + "@example.test', 'Owner', '" + ISSUER + "', 'auth0|" + slug + "')";
        try (Connection app = connectAs(APP, APP_PASSWORD); Statement s = app.createStatement()) {
            SQLException refused = assertThrows(SQLException.class, () -> s.execute("SELECT fleetops.bootstrap_organization" + args));
            assertThat(refused.getSQLState()).isEqualTo("42501");
        }
        try (Connection admin = connectAsAdministrator(); Statement s = admin.createStatement()) {
            s.execute("SELECT fleetops.bootstrap_organization" + args);
            SQLException duplicate = assertThrows(SQLException.class, () -> s.execute("SELECT fleetops.bootstrap_organization" + args));
            assertThat(duplicate.getSQLState()).isEqualTo("23505");
        }
        UserId owner = identities.activeUser(new ExternalIdentity(ISSUER, "auth0|" + slug)).orElseThrow();
        List<String> roles = gate.asPerson(owner, () -> transactions.execute(s ->
                jdbc.queryForList("SELECT role FROM fleetops.membership_role", String.class)));
        assertThat(roles).containsExactly("owner");
    }

    // ---- helpers ------------------------------------------------------------------------------

    private void revokeWithin(String lockTimeout) throws SQLException {
        try (Connection c = connectAsAdministrator()) {
            c.setAutoCommit(false);
            try (Statement s = c.createStatement()) {
                s.execute("SET LOCAL lock_timeout = '" + lockTimeout + "'");
                s.executeUpdate("UPDATE fleetops.membership SET status = 'removed' WHERE id = '" + membership + "'");
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    private String nameOf(TenantId id) throws SQLException {
        try (Connection c = connectAsAdministrator();
             PreparedStatement s = c.prepareStatement("SELECT name FROM fleetops.organization WHERE id = ?")) {
            s.setObject(1, id.value());
            try (var rs = s.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    private void identity(UserId user, String subject) throws SQLException {
        admin("INSERT INTO fleetops.user_account (id, email, display_name) VALUES (?, ?, 'Synthetic Person')",
                user.value(), user.value() + "@example.test");
        admin("INSERT INTO fleetops.external_identity (issuer, subject, user_id) VALUES (?, ?, ?)", ISSUER, subject, user.value());
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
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
