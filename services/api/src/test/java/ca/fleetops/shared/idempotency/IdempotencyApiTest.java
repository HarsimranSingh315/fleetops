package ca.fleetops.shared.idempotency;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import ca.fleetops.platform.membership.application.InvitationDelivery;
import ca.fleetops.platform.membership.application.LoginSetup;
import ca.fleetops.platform.membership.application.MembershipProblem;
import ca.fleetops.testsupport.PostgresIntegrationTest;
import ca.fleetops.testsupport.TestIssuer;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;

/**
 * FND-11 (#15), CR-14, ADR-0007: the shared idempotency contract on its sample command, creating an
 * invitation. The four required tests (lost response, changed body, parallel requests, retry after
 * rollback) and the contract's other rules, through the HTTP API with real PostgreSQL. Email delivery
 * is replaced by a counter, so "one email" is checked directly. Synthetic data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdempotencyApiTest extends PostgresIntegrationTest {

    private static final TestIssuer ISSUER = new TestIssuer();
    private static final String HEADER = "FleetOps-Organization";

    @DynamicPropertySource
    static void identity(DynamicPropertyRegistry registry) {
        registry.add("fleetops.security.environment", () -> "test");
        registry.add("fleetops.security.issuer", () -> TestIssuer.ISSUER);
        registry.add("fleetops.security.audience", () -> TestIssuer.AUDIENCE);
        registry.add("fleetops.security.jwk-set-uri", ISSUER::jwkSetUri);
        registry.add("fleetops.invitations.userinfo-uri", ISSUER::userInfoUri);
    }

    /** Counts emails handed to the "mail server"; can be made slow or failing. */
    static final class Mail implements InvitationDelivery {
        final Map<String, AtomicInteger> sent = new ConcurrentHashMap<>();
        final Map<String, Long> slowMillis = new ConcurrentHashMap<>();
        final AtomicBoolean failing = new AtomicBoolean();

        @Override
        public void send(Invitation invitation) {
            String email = invitation.email().toLowerCase();
            Long pause = slowMillis.get(email);
            if (pause != null) {
                try {
                    Thread.sleep(pause);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (failing.get()) {
                throw new MembershipProblem(MembershipProblem.Kind.DELIVERY_UNAVAILABLE);
            }
            sent.computeIfAbsent(email, e -> new AtomicInteger()).incrementAndGet();
        }

        int count(String email) {
            AtomicInteger n = sent.get(email);
            return n == null ? 0 : n.get();
        }
    }

    static final Mail MAIL = new Mail();

    @TestConfiguration
    static class Delivery {
        @Bean
        @Primary
        InvitationDelivery mail() {
            return MAIL;
        }

        @Bean
        @Primary
        LoginSetup logins() {
            return email -> Optional.of("https://login.example.test/set-password?one-time");
        }
    }

    @LocalServerPort
    int port;

    private UUID org;
    private String owner;
    private String admin;
    private String dispatcher;

    @BeforeEach
    void syntheticData() throws SQLException {
        RestAssured.port = port;
        MAIL.failing.set(false);
        org = organization();
        owner = "auth0|owner-" + shortId();
        member(org, person(owner), "owner");
        admin = "auth0|admin-" + shortId();
        member(org, person(admin), "admin");
        dispatcher = "auth0|dispatcher-" + shortId();
        member(org, person(dispatcher), "dispatcher");
    }

    // ---- the four required tests (CR-14) --------------------------------------------------------

    @Test
    void CR14_inviteRetryAfterLostResponseCreatesOneInvitation() throws SQLException {
        String email = email();
        String key = UUID.randomUUID().toString();
        Response first = invite(owner, org, key, email, "dispatcher");
        first.then().statusCode(201);
        // The answer was lost; the client sends the same request with the same key.
        Response retry = invite(owner, org, key, email, "dispatcher");
        retry.then().statusCode(201).header(IdempotentCommands.REPLAY_HEADER, "true");

        assertThat(retry.asString()).isEqualTo(first.asString());
        assertThat(first.header(IdempotentCommands.REPLAY_HEADER)).isNull();
        assertThat(invitations(email)).isEqualTo(1);
        assertThat(MAIL.count(email)).as("the mail sender is not called again").isEqualTo(1);
    }

    @Test
    void CR14_sameKeyWithAChangedBodyIs422AndChangesNothing() throws SQLException {
        String email = email();
        String key = UUID.randomUUID().toString();
        invite(owner, org, key, email, "dispatcher").then().statusCode(201);
        invite(owner, org, key, email, "accounting")
                .then().statusCode(422).body("code", equalTo("IDEMPOTENCY_KEY_REUSED"));
        invite(owner, org, key, email(), "dispatcher")
                .then().statusCode(422).body("code", equalTo("IDEMPOTENCY_KEY_REUSED"));

        assertThat(invitations(email)).isEqualTo(1);
        assertThat(text("SELECT array_to_string(roles, ',') FROM fleetops.invitation WHERE lower(email) = ?", email))
                .isEqualTo("dispatcher");
        assertThat(MAIL.count(email)).isEqualTo(1);
    }

    @Test
    void CR14_twoParallelRequestsWithOneKeyCreateOneInvitation() throws Exception {
        String email = email();
        String key = UUID.randomUUID().toString();
        MAIL.slowMillis.put(email, 1500L); // the first request is still running when the second arrives
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Response>> both = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                both.add(pool.submit(() -> invite(owner, org, key, email, "dispatcher")));
            }
            List<Response> answers = new ArrayList<>();
            for (Future<Response> f : both) {
                answers.add(f.get(20, TimeUnit.SECONDS));
            }
            assertThat(answers).allSatisfy(r -> assertThat(r.statusCode()).isEqualTo(201));
            assertThat(answers.stream().filter(r -> "true".equals(r.header(IdempotentCommands.REPLAY_HEADER)))).hasSize(1);
            assertThat(answers.get(0).asString()).isEqualTo(answers.get(1).asString());
        } finally {
            pool.shutdownNow();
            MAIL.slowMillis.remove(email);
        }
        assertThat(invitations(email)).isEqualTo(1);
        assertThat(MAIL.count(email)).isEqualTo(1);
    }

    @Test
    void CR14_retryAfterRollbackSucceedsOnce() throws SQLException {
        String email = email();
        String key = UUID.randomUUID().toString();
        MAIL.failing.set(true);
        invite(owner, org, key, email, "dispatcher").then().statusCode(503);
        assertThat(invitations(email)).isZero();
        assertThat(keys(key)).as("a rolled-back command stores no key").isZero();

        MAIL.failing.set(false);
        Response retry = invite(owner, org, key, email, "dispatcher");
        retry.then().statusCode(201);
        assertThat(retry.header(IdempotentCommands.REPLAY_HEADER)).as("the retry really ran").isNull();
        invite(owner, org, key, email, "dispatcher").then().statusCode(201).header(IdempotentCommands.REPLAY_HEADER, "true");
        assertThat(invitations(email)).isEqualTo(1);
        assertThat(MAIL.count(email)).isEqualTo(1);
    }

    // ---- the rest of the contract -----------------------------------------------------------------

    @Test
    void CR14_aMissingOrMalformedKeyIs400ForSomeoneAllowed() throws SQLException {
        String email = email();
        String random = UUID.randomUUID().toString();
        String versionOne = random.substring(0, 14) + "1" + random.substring(15); // a valid UUID, but not v4
        for (String key : new String[] { null, "", "not-a-key", versionOne, random.replace("-", "") }) {
            invite(owner, org, key, email, "dispatcher")
                    .then().statusCode(400).body("code", equalTo("IDEMPOTENCY_KEY_REQUIRED"));
        }
        assertThat(invitations(email)).isZero();
    }

    @Test
    void CR14_permissionComesBeforeTheKey() throws SQLException {
        // Not allowed to invite at all: the same 403 as before, never a key error.
        invite(dispatcher, org, null, email(), "dispatcher").then().statusCode(403).body("code", equalTo("not-allowed"));
        // Allowed to invite, but not with this role: 403 too.
        invite(admin, org, null, email(), "owner").then().statusCode(403).body("code", equalTo("not-allowed"));
        // Another organization: the same 404 as before.
        invite(owner, organization(), null, email(), "dispatcher").then().statusCode(404);
    }

    @Test
    void CR14_someoneWhoLostThePermissionGetsNoStoredResponse() throws SQLException {
        String email = email();
        String key = UUID.randomUUID().toString();
        // An owner (and only owners) may invite another owner.
        String secondOwner = "auth0|owner2-" + shortId();
        UUID secondOwnerMembership = member(org, person(secondOwner), "owner");
        invite(secondOwner, org, key, email, "owner").then().statusCode(201);
        // That person is now only an admin: still allowed to invite, but no longer to grant owner. (Done in
        // the organization, so the keep-an-owner rule sees the other owner.)
        inOrganization(org,
                "INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES ('" + org + "', '"
                        + secondOwnerMembership + "', 'admin')",
                "DELETE FROM fleetops.membership_role WHERE membership_id = '" + secondOwnerMembership + "' AND role = 'owner'");

        invite(secondOwner, org, key, email, "owner").then().statusCode(403).body("code", equalTo("not-allowed"));
        assertThat(invitations(email)).isEqualTo(1);
    }

    @Test
    void CR14_aKeyBelongsToOnePersonOrganizationAndOperation() throws SQLException {
        String key = UUID.randomUUID().toString();
        String email = email();
        invite(owner, org, key, email, "dispatcher").then().statusCode(201);
        // Another person with the same key: their own record, so the command runs.
        Response other = invite(admin, org, key, email(), "dispatcher");
        other.then().statusCode(201);
        assertThat(other.header(IdempotentCommands.REPLAY_HEADER)).isNull();
        // The same person in another organization: also a new record.
        UUID second = organization();
        member(second, userOf(owner), "owner");
        Response elsewhere = invite(owner, second, key, email, "dispatcher");
        elsewhere.then().statusCode(201);
        assertThat(elsewhere.header(IdempotentCommands.REPLAY_HEADER)).isNull();
        assertThat(keys(key)).isEqualTo(3);
    }

    @Test
    void CR14_anExpiredKeyCanBeUsedAgainWithoutThePurge() throws SQLException {
        String key = UUID.randomUUID().toString();
        invite(owner, org, key, email(), "dispatcher").then().statusCode(201);
        admin("UPDATE fleetops.idempotency_key SET created_at = now() - interval '8 days' WHERE idempotency_key = ?::uuid", key);

        String email = email();
        Response reused = invite(owner, org, key, email, "support");
        reused.then().statusCode(201);
        assertThat(reused.header(IdempotentCommands.REPLAY_HEADER)).isNull();
        assertThat(invitations(email)).isEqualTo(1);
        assertThat(keys(key)).isEqualTo(1);
    }

    @Test
    void CR14_aSecondRequestStillWaitingAfterFiveSecondsGets409() throws Exception {
        String email = email();
        String key = UUID.randomUUID().toString();
        MAIL.slowMillis.put(email, 7000L);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Response> first = pool.submit(() -> invite(owner, org, key, email, "dispatcher"));
            Thread.sleep(500);
            long started = System.nanoTime();
            invite(owner, org, key, email, "dispatcher")
                    .then().statusCode(409).body("code", equalTo("REQUEST_IN_PROGRESS"));
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).isBetween(4500L, 6900L);
            first.get(20, TimeUnit.SECONDS).then().statusCode(201);
        } finally {
            pool.shutdownNow();
            MAIL.slowMillis.remove(email);
        }
        assertThat(invitations(email)).isEqualTo(1);
        assertThat(MAIL.count(email)).isEqualTo(1);
    }

    @Test
    void CR14_onlyTheOperatorPurgesAndOnlyExpiredKeys() throws SQLException {
        String old = UUID.randomUUID().toString();
        String fresh = UUID.randomUUID().toString();
        invite(owner, org, old, email(), "dispatcher").then().statusCode(201);
        invite(owner, org, fresh, email(), "dispatcher").then().statusCode(201);
        admin("UPDATE fleetops.idempotency_key SET created_at = now() - interval '8 days' WHERE idempotency_key = ?::uuid", old);

        for (String role : List.of(APP, READONLY, WEB)) {
            try (Connection c = connectAsAdministrator(); Statement s = c.createStatement()) {
                s.execute("SET ROLE " + role);
                assertThatThrownBy(() -> s.execute("SELECT fleetops.purge_idempotency_keys()")).as(role)
                        .isInstanceOf(SQLException.class)
                        .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("42501"));
            }
        }
        try (Connection app = connectAs(APP, APP_PASSWORD); Statement s = app.createStatement()) {
            assertThatThrownBy(() -> s.execute("DELETE FROM fleetops.idempotency_key"))
                    .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("42501"));
        }
        try (Connection c = connectAsAdministrator(); Statement s = c.createStatement()) {
            s.execute("SET ROLE fleetops_operator");
            try (ResultSet rs = s.executeQuery("SELECT fleetops.purge_idempotency_keys()")) {
                rs.next();
                assertThat(rs.getInt(1)).isGreaterThanOrEqualTo(1);
            }
        }
        assertThat(keys(old)).isZero();
        assertThat(keys(fresh)).isEqualTo(1);
    }

    // ---- helpers ------------------------------------------------------------------------------

    private static Response invite(String subject, UUID organization, String key, String email, String role) {
        var request = given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, organization.toString())
                .contentType(ContentType.JSON).body(Map.of("email", email, "roles", List.of(role)));
        if (key != null) {
            request = request.header(IdempotentCommands.HEADER, key);
        }
        return request.post("/api/v1/invitations");
    }

    private static long invitations(String email) throws SQLException {
        return Long.parseLong(text("SELECT count(*)::text FROM fleetops.invitation WHERE lower(email) = ?", email));
    }

    private static long keys(String key) throws SQLException {
        return Long.parseLong(text("SELECT count(*)::text FROM fleetops.idempotency_key WHERE idempotency_key = ?::uuid", key));
    }

    private static UUID userOf(String subject) throws SQLException {
        return UUID.fromString(text("SELECT user_id::text FROM fleetops.external_identity WHERE subject = ?", subject));
    }

    private static String text(String sql, Object param) throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setObject(1, param);
            try (ResultSet rs = s.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static UUID organization() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "ik-" + shortId());
        return id;
    }

    private static UUID person(String subject) throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.user_account (id, email, display_name) VALUES (?, ?, 'Synthetic Person')",
                id, subject.replace("|", "-") + "@example.test");
        admin("INSERT INTO fleetops.external_identity (issuer, subject, user_id) VALUES (?, ?, ?)", TestIssuer.ISSUER, subject, id);
        return id;
    }

    private static UUID member(UUID org, UUID user, String role) throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.membership (id, organization_id, user_id) VALUES (?, ?, ?)", id, org, user);
        admin("INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, ?)", org, id, role);
        return id;
    }

    /** Runs statements as the administrator with the organization selected, as the database rules expect. */
    private static void inOrganization(UUID organization, String... statements) throws SQLException {
        try (Connection c = connectAsAdministrator(); Statement s = c.createStatement()) {
            s.execute("SELECT set_config('app.org_id', '" + organization + "', false)");
            for (String sql : statements) {
                s.execute(sql);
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

    private static String email() {
        return "ik-" + shortId() + "@example.test";
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
