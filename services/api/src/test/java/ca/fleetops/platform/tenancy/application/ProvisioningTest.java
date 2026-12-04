package ca.fleetops.platform.tenancy.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.platform.tenancy.domain.ExternalIdentity;
import ca.fleetops.platform.tenancy.domain.UserId;
import ca.fleetops.testsupport.PostgresIntegrationTest;

/**
 * #63: carrier provisioning is an operator-only database function (PLT-01, PLT-02; ADR-0005 decision 12).
 * Atomic, never links accounts by email, rejects duplicates, records every outcome. Synthetic data only.
 */
@SpringBootTest
class ProvisioningTest extends PostgresIntegrationTest {

    private static final String ISSUER = "https://issuer.fleetops.test/";
    private static final String OPERATOR = "fleetops_operator";

    @Autowired
    IdentityResolver identities;

    @Autowired
    MembershipGate gate;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TransactionTemplate transactions;

    @Test
    void PLT01_operatorProvisionsOrganizationAndOwnerAtomically() throws SQLException {
        String slug = slug();
        UUID org = provision(slug, "auth0|" + slug, slug + "@example.test");
        UserId owner = identities.activeUser(new ExternalIdentity(ISSUER, "auth0|" + slug)).orElseThrow();
        List<String> roles = gate.asPerson(owner, () -> transactions.execute(s ->
                jdbc.queryForList("SELECT role FROM fleetops.membership_role WHERE organization_id = ?", String.class, org)));
        assertThat(roles).containsExactly("owner");
        assertThat(records(slug)).containsExactly("created");
    }

    @Test
    void PLT01_onlyTheOperatorRoleCanProvision() throws SQLException {
        String call = "SELECT fleetops.provision_organization('x-" + UUID.randomUUID().toString().substring(0, 8)
                + "', 'X', '" + ISSUER + "', 'auth0|x', 'x@example.test', 'X')";
        try (Connection app = connectAs(APP, APP_PASSWORD); Statement s = app.createStatement()) {
            assertThat(assertThrows(SQLException.class, () -> s.execute(call)).getSQLState()).isEqualTo("42501");
            assertThat(assertThrows(SQLException.class, () -> s.execute(
                    "SELECT fleetops.record_provisioning_failure('x', 'y')")).getSQLState()).isEqualTo("42501");
            assertThat(assertThrows(SQLException.class, () -> s.execute(
                    "SELECT * FROM fleetops.provisioning_record")).getSQLState()).isEqualTo("42501");
            assertThat(assertThrows(SQLException.class, () -> s.execute(
                    "INSERT INTO fleetops.provisioning_record (slug, outcome) VALUES ('x', 'created')")).getSQLState()).isEqualTo("42501");
        }
        try (Connection admin = connectAsAdministrator(); Statement s = admin.createStatement()) {
            s.execute("SET ROLE " + READONLY);
            assertThat(assertThrows(SQLException.class, () -> s.execute(call)).getSQLState()).isEqualTo("42501");
        }
        try (Connection admin = connectAsAdministrator(); Statement s = admin.createStatement();
             ResultSet rs = s.executeQuery("SELECT rolname FROM pg_roles r WHERE has_function_privilege(r.oid, "
                     + "'fleetops.provision_organization(text,text,text,text,text,text)', 'EXECUTE') "
                     + "AND rolname LIKE 'fleetops%' ORDER BY 1")) {
            List<String> allowed = new ArrayList<>();
            while (rs.next()) {
                allowed.add(rs.getString(1));
            }
            // The owner owns the function; the operator role is the only grantee. Nobody else.
            assertThat(allowed).containsExactly("fleetops_operator", "fleetops_owner");
        }
    }

    @Test
    void PLT01_duplicateSlugIsRejectedAndNothingIsLeftBehind() throws SQLException {
        String slug = slug();
        provision(slug, "auth0|" + slug, slug + "@example.test");
        String newcomer = "auth0|new-" + slug;
        SQLException duplicate = assertThrows(SQLException.class,
                () -> provision(slug, newcomer, "new-" + slug + "@example.test"));
        assertThat(duplicate.getSQLState()).isEqualTo("23505");
        // The newcomer's account and identity were rolled back with the failed call.
        assertThat(identities.activeUser(new ExternalIdentity(ISSUER, newcomer))).isEmpty();
        assertThat(count("SELECT count(*) FROM fleetops.user_account WHERE email = ?", "new-" + slug + "@example.test")).isZero();
    }

    @Test
    void PLT02_existingIdentityCanOwnAnotherOrganization() throws SQLException {
        String first = slug();
        String second = slug();
        String subject = "auth0|" + first;
        provision(first, subject, first + "@example.test");
        // Email and name are ignored for an existing identity: matched by issuer + subject only.
        provision(second, subject, "ignored-" + second + "@example.test");
        UserId owner = identities.activeUser(new ExternalIdentity(ISSUER, subject)).orElseThrow();
        List<String> orgs = gate.asPerson(owner, () -> transactions.execute(s ->
                jdbc.queryForList("SELECT o.slug FROM fleetops.organization o ORDER BY o.slug", String.class)));
        assertThat(orgs).containsExactlyInAnyOrder(first, second);
        assertThat(count("SELECT count(*) FROM fleetops.user_account WHERE email = ?", "ignored-" + second + "@example.test")).isZero();
    }

    @Test
    void PLT02_accountsAreNeverLinkedByEmail() throws SQLException {
        String first = slug();
        provision(first, "auth0|" + first, first + "@example.test");
        // A different identity with the same email is refused, not attached to the existing account.
        SQLException clash = assertThrows(SQLException.class,
                () -> provision(slug(), "google-oauth2|" + first, first.toUpperCase() + "@EXAMPLE.TEST"));
        assertThat(clash.getSQLState()).isEqualTo("23505");
        assertThat(identities.activeUser(new ExternalIdentity(ISSUER, "google-oauth2|" + first))).isEmpty();
    }

    @Test
    void PLT01_concurrentProvisioningOfTheSameSlugCreatesExactlyOne() throws Exception {
        String slug = slug();
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Boolean>> attempts = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            int n = i;
            attempts.add(() -> {
                start.await(10, TimeUnit.SECONDS);
                try {
                    provision(slug, "auth0|race-" + n + "-" + slug, "race-" + n + "-" + slug + "@example.test");
                    return true;
                } catch (SQLException e) {
                    assertThat(e.getSQLState()).isEqualTo("23505");
                    return false;
                }
            });
        }
        List<Boolean> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (Callable<Boolean> attempt : attempts) {
                futures.add(pool.submit(attempt));
            }
            start.countDown();
            for (Future<Boolean> f : futures) {
                results.add(f.get(30, TimeUnit.SECONDS));
            }
        }
        assertThat(results).containsOnlyOnce(true);
        assertThat(count("SELECT count(*) FROM fleetops.organization WHERE slug = ?", slug)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM fleetops.user_account WHERE email LIKE ?", "race-%-" + slug + "@example.test")).isEqualTo(1);
    }

    @Test
    void PLT01_failedProvisioningIsRecorded() throws SQLException {
        String slug = slug();
        try (Connection c = connectAsAdministrator(); Statement s = c.createStatement()) {
            s.execute("SET ROLE " + OPERATOR);
            s.execute("SELECT fleetops.record_provisioning_failure('" + slug + "', 'duplicate slug')");
        }
        assertThat(records(slug)).containsExactly("failed");
    }

    // ---- helpers ------------------------------------------------------------------------------

    /** Provisions as an operator would: an operator login acting as fleetops_operator. */
    private static UUID provision(String slug, String subject, String email) throws SQLException {
        try (Connection c = connectAsAdministrator()) {
            try (Statement s = c.createStatement()) {
                s.execute("SET ROLE " + OPERATOR);
            }
            try (PreparedStatement p = c.prepareStatement(
                    "SELECT fleetops.provision_organization(?, 'Synthetic Carrier', ?, ?, ?, 'Synthetic Owner')")) {
                p.setString(1, slug);
                p.setString(2, ISSUER);
                p.setString(3, subject);
                p.setString(4, email);
                try (ResultSet rs = p.executeQuery()) {
                    rs.next();
                    return rs.getObject(1, UUID.class);
                }
            }
        }
    }

    private static List<String> records(String slug) throws SQLException {
        List<String> outcomes = new ArrayList<>();
        try (Connection c = connectAsAdministrator();
             PreparedStatement p = c.prepareStatement("SELECT outcome FROM fleetops.provisioning_record WHERE slug = ?")) {
            p.setString(1, slug);
            try (ResultSet rs = p.executeQuery()) {
                while (rs.next()) {
                    outcomes.add(rs.getString(1));
                }
            }
        }
        return outcomes;
    }

    private static long count(String sql, String param) throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement p = c.prepareStatement(sql)) {
            p.setString(1, param);
            try (ResultSet rs = p.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private static String slug() {
        return "prov-" + UUID.randomUUID().toString().substring(0, 8);
    }
}
