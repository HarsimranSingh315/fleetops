package ca.fleetops.platform.membership;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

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
 * ID-3a (#17) acceptance for PLT-04 through the HTTP API, called directly as an attacker would. Synthetic
 * data only. Email delivery is replaced by {@link Outbox}, which keeps the token the real email would carry.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class InvitationApiTest extends PostgresIntegrationTest {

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

    /** Keeps the last invitation sent to each address, as the inbox would. */
    static final class Outbox implements InvitationDelivery {
        final Map<String, String> tokens = new ConcurrentHashMap<>();
        final AtomicBoolean failing = new AtomicBoolean();

        @Override
        public void send(Invitation invitation) {
            if (failing.get()) {
                throw new MembershipProblem(MembershipProblem.Kind.DELIVERY_UNAVAILABLE);
            }
            tokens.put(invitation.email().toLowerCase(), invitation.token());
        }
    }

    static final Outbox OUTBOX = new Outbox();

    /** Stands in for Auth0: emails in {@code signsIn} already have a login; others get a link. */
    static final class Logins implements LoginSetup {
        final Set<String> signsIn = ConcurrentHashMap.newKeySet();
        final List<String> asked = new java.util.concurrent.CopyOnWriteArrayList<>();

        @Override
        public Optional<String> setPasswordLink(String email) {
            asked.add(email);
            return signsIn.contains(email) ? Optional.empty() : Optional.of("https://login.example.test/set-password?one-time");
        }
    }

    static final Logins LOGINS = new Logins();

    @TestConfiguration
    static class Delivery {
        @Bean
        @Primary
        InvitationDelivery outbox() {
            return OUTBOX;
        }

        @Bean
        @Primary
        LoginSetup logins() {
            return LOGINS;
        }
    }

    @LocalServerPort
    int port;

    private UUID orgA;
    private UUID orgB;
    private String owner;
    private UUID ownerMembership;
    private String admin;
    private UUID adminMembership;
    private String dispatcher;
    private UUID dispatcherMembership;
    private String ownerB;

    @BeforeEach
    void syntheticData() throws SQLException {
        RestAssured.port = port;
        OUTBOX.failing.set(false);
        orgA = organization("alpha-" + shortId(), "Alpha Freight");
        orgB = organization("bravo-" + shortId(), "Bravo Haulage");
        owner = "auth0|" + shortId();
        ownerMembership = member(orgA, person(owner), "owner");
        admin = "auth0|" + shortId();
        adminMembership = member(orgA, person(admin), "admin");
        dispatcher = "auth0|" + shortId();
        dispatcherMembership = member(orgA, person(dispatcher), "dispatcher");
        ownerB = "auth0|" + shortId();
        member(orgB, person(ownerB), "owner");
    }

    // ---- invite and accept --------------------------------------------------------------------

    @Test
    void PLT04_ownerInvitesAndANewPersonAcceptsWithTheirVerifiedEmail() {
        String email = newEmail();
        invite(owner, orgA, email, "dispatcher", "accounting")
            .then().statusCode(201)
            .body("email", equalTo(email))
            .body("status", equalTo("pending"))
            .body("roles", containsInAnyOrder("dispatcher", "accounting"));

        String invitee = "auth0|" + shortId();
        ISSUER.setUserInfo(invitee, email.toUpperCase(), true);
        accept(invitee, OUTBOX.tokens.get(email))
            .then().statusCode(200)
            .body("organizationId", equalTo(orgA.toString()));

        given().auth().oauth2(ISSUER.accessToken(invitee)).when().get("/api/v1/me")
            .then().statusCode(200)
            .body("memberships", hasSize(1))
            .body("memberships[0].organizationId", equalTo(orgA.toString()))
            .body("memberships[0].roles", containsInAnyOrder("accounting", "dispatcher"));
    }

    @Test
    void PLT04_anExistingFleetOpsPersonCanJoinAnotherOrganization() throws SQLException {
        String email = newEmail();
        String someone = "auth0|" + shortId();
        UUID user = person(someone, email);
        member(orgB, user, "dispatcher");
        invite(owner, orgA, email, "support").then().statusCode(201);
        ISSUER.setUserInfo(someone, email, true);
        accept(someone, OUTBOX.tokens.get(email)).then().statusCode(200);
        given().auth().oauth2(ISSUER.accessToken(someone)).when().get("/api/v1/me")
            .then().statusCode(200).body("memberships", hasSize(2));
    }

    @Test
    void PLT04_reusedInvitationFails() {
        String email = newEmail();
        invite(owner, orgA, email, "dispatcher").then().statusCode(201);
        String token = OUTBOX.tokens.get(email);
        String first = "auth0|" + shortId();
        ISSUER.setUserInfo(first, email, true);
        accept(first, token).then().statusCode(200);
        accept(first, token).then().statusCode(404).body("code", equalTo("invitation-not-valid"));
        String second = "auth0|" + shortId();
        ISSUER.setUserInfo(second, email, true);
        accept(second, token).then().statusCode(404).body("code", equalTo("invitation-not-valid"));
    }

    @Test
    void PLT04_expiredInvitationFails() throws SQLException {
        String email = newEmail();
        invite(owner, orgA, email, "dispatcher").then().statusCode(201);
        admin("UPDATE fleetops.invitation SET created_at = now() - interval '8 days', expires_at = now() - interval '1 day' "
                + "WHERE organization_id = ? AND email = ?", orgA, email);
        String invitee = "auth0|" + shortId();
        ISSUER.setUserInfo(invitee, email, true);
        accept(invitee, OUTBOX.tokens.get(email)).then().statusCode(404).body("code", equalTo("invitation-not-valid"));
        listInvitations(owner, orgA).then().statusCode(200).body("find { it.email == '" + email + "' }.status", equalTo("expired"));
    }

    @Test
    void PLT04_revokedOrReplacedInvitationFails() {
        String email = newEmail();
        invite(owner, orgA, email, "dispatcher").then().statusCode(201);
        String first = OUTBOX.tokens.get(email);
        // A new invitation to the same address replaces the open one.
        invite(owner, orgA, email, "support").then().statusCode(201);
        String second = OUTBOX.tokens.get(email);
        String invitee = "auth0|" + shortId();
        ISSUER.setUserInfo(invitee, email, true);
        accept(invitee, first).then().statusCode(404);

        String id = listInvitations(owner, orgA).then().extract().path("find { it.status == 'pending' && it.email == '" + email + "' }.id");
        given().auth().oauth2(ISSUER.accessToken(owner)).header(HEADER, orgA.toString())
            .when().delete("/api/v1/invitations/" + id).then().statusCode(204);
        accept(invitee, second).then().statusCode(404).body("code", equalTo("invitation-not-valid"));
    }

    @Test
    void PLT04_invitationForAnotherEmailFails() {
        String email = newEmail();
        invite(owner, orgA, email, "dispatcher").then().statusCode(201);
        String stranger = "auth0|" + shortId();
        ISSUER.setUserInfo(stranger, newEmail(), true);
        accept(stranger, OUTBOX.tokens.get(email)).then().statusCode(404).body("code", equalTo("invitation-not-valid"));
    }

    @Test
    void PLT04_unverifiedEmailFails() {
        String email = newEmail();
        invite(owner, orgA, email, "dispatcher").then().statusCode(201);
        String invitee = "auth0|" + shortId();
        ISSUER.setUserInfo(invitee, email, false);
        accept(invitee, OUTBOX.tokens.get(email)).then().statusCode(403).body("code", equalTo("email-not-verified"));
        // Still usable once the email is verified.
        ISSUER.setUserInfo(invitee, email, true);
        accept(invitee, OUTBOX.tokens.get(email)).then().statusCode(200);
    }

    @Test
    void PLT04_madeUpTokensFailTheSameWay() {
        String invitee = "auth0|" + shortId();
        ISSUER.setUserInfo(invitee, newEmail(), true);
        accept(invitee, "not-a-token").then().statusCode(404).body("code", equalTo("invitation-not-valid"));
        accept(invitee, "A".repeat(43)).then().statusCode(404).body("code", equalTo("invitation-not-valid"));
    }

    @Test
    void PLT04_withoutAnAccountOnlyAcceptingIsAllowed() {
        String stranger = "auth0|" + shortId();
        given().auth().oauth2(ISSUER.accessToken(stranger)).when().get("/api/v1/me").then().statusCode(403);
        given().auth().oauth2(ISSUER.accessToken(stranger)).header(HEADER, orgA.toString())
            .when().get("/api/v1/invitations").then().statusCode(403);
        given().contentType(ContentType.JSON).body(Map.of("token", "x"))
            .when().post("/api/v1/invitations/accept").then().statusCode(401);
    }

    @Test
    void PLT04_tokenIsNeverReturnedOrStored() throws SQLException {
        String email = newEmail();
        String body = invite(owner, orgA, email, "dispatcher").then().statusCode(201).extract().asString();
        String token = OUTBOX.tokens.get(email);
        assertThat(body).doesNotContain(token);
        assertThat(listInvitations(owner, orgA).then().statusCode(200).extract().asString()).doesNotContain(token);
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(
                "SELECT count(*) FROM fleetops.invitation WHERE token_hash = ? OR position(? in token_hash) > 0")) {
            s.setString(1, token);
            s.setString(2, token);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                assertThat(rs.getInt(1)).isZero();
            }
        }
    }

    @Test
    void PLT04_failedDeliverySavesNothing() {
        OUTBOX.failing.set(true);
        String email = newEmail();
        invite(owner, orgA, email, "dispatcher").then().statusCode(503).body("code", equalTo("delivery-unavailable"));
        OUTBOX.failing.set(false);
        listInvitations(owner, orgA).then().statusCode(200).body("email", not(hasItem(email)));
    }

    // ---- before sign-in: looking at an invitation and setting up a login (ID-3b) --------------

    @Test
    void PLT04_anOpenInvitationCanBeSeenWithItsTokenAndNothingElse() {
        String email = newEmail();
        invite(owner, orgA, email, "dispatcher").then().statusCode(201);
        String token = OUTBOX.tokens.get(email);
        withoutSignIn(token, "lookup").then().statusCode(200)
            .body("organizationName", equalTo("Alpha Freight"))
            .body("email", equalTo(email));
        withoutSignIn("B".repeat(43), "lookup").then().statusCode(404).body("code", equalTo("invitation-not-valid"));
        withoutSignIn("short", "lookup").then().statusCode(404);
        String id = listInvitations(owner, orgA).then().extract().path("find { it.email == '" + email + "' }.id");
        given().auth().oauth2(ISSUER.accessToken(owner)).header(HEADER, orgA.toString())
            .when().delete("/api/v1/invitations/" + id).then().statusCode(204);
        withoutSignIn(token, "lookup").then().statusCode(404);
    }

    @Test
    void PLT04_loginSetupGivesALinkOnlyForAnOpenInvitation() {
        String email = newEmail();
        invite(owner, orgA, email, "dispatcher").then().statusCode(201);
        String token = OUTBOX.tokens.get(email);
        withoutSignIn(token, "login-setup").then().statusCode(200)
            .body("next", equalTo("set-password"))
            .body("setPasswordUrl", equalTo("https://login.example.test/set-password?one-time"));
        LOGINS.signsIn.add(email);
        withoutSignIn(token, "login-setup").then().statusCode(200).body("next", equalTo("existing-login"));

        int asked = LOGINS.asked.size();
        withoutSignIn("C".repeat(43), "login-setup").then().statusCode(404).body("code", equalTo("invitation-not-valid"));
        assertThat(LOGINS.asked).as("no login is prepared without a valid invitation").hasSize(asked);
    }

    // ---- who may invite what ------------------------------------------------------------------

    @Test
    void PLT04_onlyOwnersAndAdminsInvite() {
        invite(dispatcher, orgA, newEmail(), "dispatcher").then().statusCode(403).body("code", equalTo("not-allowed"));
        listInvitations(dispatcher, orgA).then().statusCode(403);
        invite(admin, orgA, newEmail(), "dispatcher").then().statusCode(201);
    }

    @Test
    void PLT04_adminCannotGrantOwnerAndNobodyInvitesDrivers() {
        invite(admin, orgA, newEmail(), "owner").then().statusCode(403);
        invite(owner, orgA, newEmail(), "driver").then().statusCode(400);
        invite(owner, orgA, newEmail()).then().statusCode(400);
        invite(owner, orgA, "not-an-email", "dispatcher").then().statusCode(400);
        invite(owner, orgA, newEmail(), "owner").then().statusCode(201);
    }

    @Test
    void PLT04_anotherTenantsInvitationsAreInvisible() {
        String email = newEmail();
        invite(owner, orgA, email, "dispatcher").then().statusCode(201);
        String id = listInvitations(owner, orgA).then().extract().path("find { it.email == '" + email + "' }.id");
        listInvitations(ownerB, orgB).then().statusCode(200).body("email", not(hasItem(email)));
        given().auth().oauth2(ISSUER.accessToken(ownerB)).header(HEADER, orgB.toString())
            .when().delete("/api/v1/invitations/" + id).then().statusCode(404);
        // Naming tenant A while signed in as B's owner is refused before anything runs.
        listInvitations(ownerB, orgA).then().statusCode(404);
    }

    @Test
    void PLT04_alreadyActiveMemberIsNotInvitedAgain() throws SQLException {
        String email = newEmail();
        member(orgA, person("auth0|" + shortId(), email), "dispatcher");
        invite(owner, orgA, email, "dispatcher").then().statusCode(409).body("code", equalTo("already-member"));
    }

    // ---- members and the last-owner rule ------------------------------------------------------

    @Test
    void PLT04_lastOwnerCannotBeRemovedDemotedOrLeave() {
        remove(owner, orgA, ownerMembership).then().statusCode(409).body("code", equalTo("last-owner"));
        // An admin can't remove or demote an owner at all.
        remove(admin, orgA, ownerMembership).then().statusCode(403);
        changeRoles(admin, orgA, ownerMembership, "admin").then().statusCode(403);
    }

    @Test
    void PLT04_ownershipIsTransferredByGrantingItFirst() {
        changeRoles(owner, orgA, adminMembership, "owner", "admin").then().statusCode(200)
            .body("roles", containsInAnyOrder("admin", "owner"));
        // Now the former admin is an owner and can demote the first owner, who then can't undo it.
        changeRoles(admin, orgA, ownerMembership, "dispatcher").then().statusCode(200);
        changeRoles(owner, orgA, adminMembership, "dispatcher").then().statusCode(403);
        // The remaining owner is the last one.
        remove(admin, orgA, adminMembership).then().statusCode(409).body("code", equalTo("last-owner"));
    }

    @Test
    void PLT04_nobodyChangesTheirOwnRoles() {
        changeRoles(owner, orgA, ownerMembership, "owner", "dispatcher").then().statusCode(403).body("code", equalTo("own-roles"));
        changeRoles(admin, orgA, adminMembership, "owner").then().statusCode(403).body("code", equalTo("own-roles"));
    }

    @Test
    void PLT04_onlyOwnersAndAdminsManageMembers() {
        changeRoles(dispatcher, orgA, adminMembership, "dispatcher").then().statusCode(403);
        remove(dispatcher, orgA, adminMembership).then().statusCode(403);
        given().auth().oauth2(ISSUER.accessToken(dispatcher)).header(HEADER, orgA.toString())
            .when().get("/api/v1/memberships").then().statusCode(403);
        given().auth().oauth2(ISSUER.accessToken(owner)).header(HEADER, orgA.toString())
            .when().get("/api/v1/memberships").then().statusCode(200).body("$", hasSize(3));
    }

    @Test
    void PLT04_removedMemberLosesAccessOnTheNextRequest() {
        me(dispatcher, orgA).then().statusCode(200);
        remove(admin, orgA, dispatcherMembership).then().statusCode(204);
        me(dispatcher, orgA).then().statusCode(404);
    }

    @Test
    void PLT04_anyoneCanLeave() {
        remove(dispatcher, orgA, dispatcherMembership).then().statusCode(204);
        me(dispatcher, orgA).then().statusCode(404);
    }

    @Test
    void PLT04_removedMemberCanBeInvitedBackWithNewRoles() throws SQLException {
        String email = "back-" + shortId() + "@example.test";
        String subject = "auth0|" + shortId();
        UUID membership = member(orgA, person(subject, email), "manager");
        remove(owner, orgA, membership).then().statusCode(204);
        invite(owner, orgA, email, "support").then().statusCode(201);
        ISSUER.setUserInfo(subject, email, true);
        accept(subject, OUTBOX.tokens.get(email)).then().statusCode(200);
        me(subject, orgA).then().statusCode(200).body("memberships[0].roles", equalTo(List.of("support")));
    }

    @Test
    void PLT04_anotherTenantsMembersCannotBeChanged() {
        changeRoles(ownerB, orgB, dispatcherMembership, "admin").then().statusCode(404);
        remove(ownerB, orgB, dispatcherMembership).then().statusCode(404);
    }

    // ---- helpers ------------------------------------------------------------------------------

    private static Response invite(String subject, UUID org, String email, String... roles) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, org.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(ContentType.JSON).body(Map.of("email", email, "roles", List.of(roles)))
                .when().post("/api/v1/invitations");
    }

    private static Response withoutSignIn(String token, String action) {
        return given().contentType(ContentType.JSON).body(Map.of("token", token))
                .when().post("/api/v1/invitations/" + action);
    }

    private static Response listInvitations(String subject, UUID org) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, org.toString())
                .when().get("/api/v1/invitations");
    }

    private static Response accept(String subject, String token) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).contentType(ContentType.JSON)
                .body(Map.of("token", token == null ? "" : token))
                .when().post("/api/v1/invitations/accept");
    }

    private static Response changeRoles(String subject, UUID org, UUID membership, String... roles) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, org.toString())
                .contentType(ContentType.JSON).body(Map.of("roles", List.of(roles)))
                .when().patch("/api/v1/memberships/" + membership + "/roles");
    }

    private static Response remove(String subject, UUID org, UUID membership) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, org.toString())
                .when().delete("/api/v1/memberships/" + membership);
    }

    private static Response me(String subject, UUID org) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, org.toString()).when().get("/api/v1/me");
    }

    private UUID organization(String slug, String name) throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, ?)", id, slug, name);
        return id;
    }

    private UUID person(String subject) throws SQLException {
        return person(subject, subject.replace("|", "-") + "@example.test");
    }

    private UUID person(String subject, String email) throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.user_account (id, email, display_name) VALUES (?, ?, 'Synthetic Person')", id, email);
        admin("INSERT INTO fleetops.external_identity (issuer, subject, user_id) VALUES (?, ?, ?)",
                TestIssuer.ISSUER, subject, id);
        return id;
    }

    private UUID member(UUID org, UUID user, String... roles) throws SQLException {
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

    private static String newEmail() {
        return "invitee-" + shortId() + "@example.test";
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
