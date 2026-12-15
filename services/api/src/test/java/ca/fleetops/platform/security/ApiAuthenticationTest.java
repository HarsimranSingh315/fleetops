package ca.fleetops.platform.security;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import ca.fleetops.testsupport.PostgresIntegrationTest;
import ca.fleetops.testsupport.TestIssuer;
import io.restassured.RestAssured;
import io.restassured.response.Response;

/**
 * ID-1 (#60) acceptance: the API accepts only valid access tokens from the configured issuer for the
 * FleetOps API (PLT-03, ADR-0005), finds the person only by issuer + subject, and treats the
 * organization header as untrusted (SEC-01 as clarified by CR-28). Every call here goes straight to the
 * API, bypassing the web app, as an attacker would. Deny by default (SEC-07). Synthetic data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApiAuthenticationTest extends PostgresIntegrationTest {

    private static final TestIssuer ISSUER = new TestIssuer();
    private static final String HEADER = "FleetOps-Organization";

    @DynamicPropertySource
    static void identity(DynamicPropertyRegistry registry) {
        registry.add("fleetops.security.environment", () -> "test");
        registry.add("fleetops.security.issuer", () -> TestIssuer.ISSUER);
        registry.add("fleetops.security.audience", () -> TestIssuer.AUDIENCE);
        registry.add("fleetops.security.jwk-set-uri", ISSUER::jwkSetUri);
    }

    @LocalServerPort
    int port;

    private UUID orgA;
    private UUID orgB;
    private UUID userA;
    private String subjectA;
    private UUID membershipA;

    @BeforeEach
    void syntheticData() throws SQLException {
        RestAssured.port = port;
        ISSUER.setDown(false);
        orgA = organization("alpha-" + shortId(), "Alpha Freight");
        orgB = organization("bravo-" + shortId(), "Bravo Haulage");
        subjectA = "auth0|" + shortId();
        userA = person(subjectA);
        membershipA = member(orgA, userA, "dispatcher", "accounting");
        member(orgB, person("auth0|" + shortId()), "owner");
    }

    // ---- tokens (PLT-03, ADR-0005) ------------------------------------------------------------

    @Test
    void PLT03_validAccessTokenReturnsOwnAccountAndMemberships() {
        me(ISSUER.accessToken(subjectA), null)
            .then().statusCode(200)
            .body("userId", equalTo(userA.toString()))
            .body("selectedOrganizationId", nullValue())
            .body("memberships", hasSize(1))
            .body("memberships[0].organizationId", equalTo(orgA.toString()))
            .body("memberships[0].roles", containsInAnyOrder("accounting", "dispatcher"));
    }

    @Test
    void SEC07_meGivesEachMembershipItsIdAndEffectivePermissionsPerOrganization() throws SQLException {
        // G-8: the same person in two organizations, with different roles in each.
        UUID membershipB = member(orgB, userA, "manager");
        io.restassured.path.json.JsonPath all = me(ISSUER.accessToken(subjectA), null).then().statusCode(200).extract().jsonPath();
        assertThat(all.getList("memberships")).hasSize(2);
        assertThat(membership(all, orgA).get("membershipId")).isEqualTo(membershipA.toString());
        assertThat(membership(all, orgB).get("membershipId")).isEqualTo(membershipB.toString());
        // Permissions come from the server's own matrix, per organization: never one organization's roles in another.
        assertThat(membership(all, orgA).get("permissions"))
                .isEqualTo(ca.fleetops.platform.authorization.RolePermissions.effective(java.util.List.of("accounting", "dispatcher"), "active"));
        assertThat(membership(all, orgB).get("permissions"))
                .isEqualTo(ca.fleetops.platform.authorization.RolePermissions.effective(java.util.List.of("manager"), "active"));
        assertThat(permissions(all, orgA)).contains("charges.approve", "loads.dispatch");
        assertThat(permissions(all, orgB)).contains("work.assign").doesNotContain("billing.read",
                "charges.approve");
        // Existing fields are unchanged (backward compatible).
        assertThat(membership(all, orgA).get("roles")).isEqualTo(java.util.List.of("accounting", "dispatcher"));
        assertThat(membership(all, orgA).get("organizationStatus")).isEqualTo("active");
        // With an organization selected, only that membership.
        me(ISSUER.accessToken(subjectA), orgB.toString()).then().statusCode(200)
                .body("memberships", hasSize(1)).body("memberships[0].membershipId", equalTo(membershipB.toString()));
    }

    @Test
    void SEC07_mePermissionsFollowRoleChangesRevokedMembershipsAndSuspension() throws SQLException {
        UUID membershipB = member(orgB, userA, "accounting");
        // A role change shows on the next request: nothing is cached.
        admin("UPDATE fleetops.membership_role SET role = 'support' WHERE membership_id = ?", membershipB);
        io.restassured.path.json.JsonPath changed = me(ISSUER.accessToken(subjectA), null).then().statusCode(200).extract().jsonPath();
        assertThat(membership(changed, orgB).get("roles")).isEqualTo(java.util.List.of("support"));
        assertThat(permissions(changed, orgB)).doesNotContain("billing.read", "charges.approve")
                .contains("loads.view");
        // A suspended organization: listed, read only, so only reading permissions.
        admin("UPDATE fleetops.organization SET status = 'suspended' WHERE id = ?", orgA);
        io.restassured.path.json.JsonPath suspended = me(ISSUER.accessToken(subjectA), null).then().statusCode(200).extract().jsonPath();
        assertThat(membership(suspended, orgA).get("organizationStatus")).isEqualTo("suspended");
        assertThat(membership(suspended, orgA).get("permissions"))
                .isEqualTo(ca.fleetops.platform.authorization.RolePermissions.effective(java.util.List.of("accounting", "dispatcher"), "suspended"));
        assertThat(permissions(suspended, orgA)).contains("loads.view", "billing.read")
                .doesNotContain("loads.dispatch", "charges.approve", "membership.leave");
        // A revoked membership disappears, with its permissions; asking for that organization is refused.
        admin("UPDATE fleetops.membership SET status = 'removed' WHERE id = ?", membershipB);
        io.restassured.path.json.JsonPath revoked = me(ISSUER.accessToken(subjectA), null).then().statusCode(200).extract().jsonPath();
        assertThat(revoked.getList("memberships.organizationId", String.class)).containsExactly(orgA.toString());
        assertThat(me(ISSUER.accessToken(subjectA), orgB.toString()).then().extract().statusCode()).isIn(403, 404);
    }

    @SuppressWarnings("unchecked")
    private static java.util.List<String> permissions(io.restassured.path.json.JsonPath me, UUID organization) {
        return (java.util.List<String>) membership(me, organization).get("permissions");
    }

    @SuppressWarnings("unchecked")
    private static java.util.Map<String, Object> membership(io.restassured.path.json.JsonPath me, UUID organization) {
        java.util.List<java.util.Map<String, Object>> list = me.getList("memberships");
        return list.stream().filter(m -> organization.toString().equals(m.get("organizationId"))).findFirst().orElseThrow();
    }

    @Test
    void PLT03_missingTokenIsRejected() {
        expect401(given().when().get("/api/v1/me"));
    }

    @Test
    void PLT03_expiredTokenIsRejected() {
        expect401(me(ISSUER.accessToken(subjectA, c -> c
                .issueTime(Date.from(Instant.now().minusSeconds(3600)))
                .notBeforeTime(Date.from(Instant.now().minusSeconds(3600)))
                .expirationTime(Date.from(Instant.now().minusSeconds(600)))), null));
    }

    @Test
    void PLT03_notYetValidTokenIsRejected() {
        expect401(me(ISSUER.accessToken(subjectA, c -> c.notBeforeTime(Date.from(Instant.now().plusSeconds(600)))), null));
    }

    @Test
    void PLT03_tokenWithoutExpiryIsRejected() {
        expect401(me(ISSUER.accessToken(subjectA, c -> c.expirationTime(null)), null));
    }

    @Test
    void PLT03_tokenSignedByAnotherKeyIsRejected() {
        expect401(me(ISSUER.tokenFromUnknownKey(subjectA), null));
    }

    @Test
    void PLT03_tamperedTokenIsRejected() {
        String[] parts = ISSUER.accessToken(subjectA).split("\\.");
        String otherPayload = ISSUER.accessToken("auth0|someone-else").split("\\.")[1];
        expect401(me(parts[0] + "." + otherPayload + "." + parts[2], null));
    }

    @Test
    void PLT03_wrongIssuerIsRejected() {
        expect401(me(ISSUER.accessToken(subjectA, c -> c.issuer("https://evil.example/")), null));
    }

    @Test
    void PLT03_wrongAudienceIsRejected() {
        expect401(me(ISSUER.accessToken(subjectA, c -> c.audience("https://another-api.example")), null));
    }

    @Test
    void PLT03_idTokenIsNotAcceptedAsAccessToken() {
        expect401(me(ISSUER.idToken(subjectA), null));
        expect401(me(ISSUER.tokenWithTypeJwt(subjectA), null));
    }

    @Test
    void PLT03_onlyRs256SignaturesAreAccepted() {
        expect401(me(ISSUER.hs256Token(subjectA), null));
    }

    @Test
    void PLT03_identityProviderOutageFailsClosed() {
        ISSUER.setDown(true);
        // A key the API hasn't cached forces a key fetch, which fails: 401, never 500, never allowed.
        expect401(me(ISSUER.tokenFromUnknownKey(subjectA), null));
        ISSUER.setDown(false);
        me(ISSUER.accessToken(subjectA), null).then().statusCode(200);
    }

    @Test
    void PLT03_unknownIdentityHasNoAccess() {
        // A valid token for a person FleetOps doesn't know. Never matched by email.
        me(ISSUER.accessToken("auth0|" + shortId(), c -> c.claim("email", "dispatch@example.test")), null)
            .then().statusCode(403).contentType("application/problem+json");
    }

    @Test
    void PLT03_disabledAccountHasNoAccess() throws SQLException {
        admin("UPDATE fleetops.user_account SET status = 'disabled' WHERE id = ?", userA);
        me(ISSUER.accessToken(subjectA), null).then().statusCode(403);
        me(ISSUER.accessToken(subjectA), orgA.toString()).then().statusCode(403);
    }

    // ---- organization header (SEC-01 + CR-28) -------------------------------------------------

    @Test
    void SEC01_selectedOrganizationNeedsAnActiveMembership() {
        me(ISSUER.accessToken(subjectA), orgA.toString())
            .then().statusCode(200)
            .body("selectedOrganizationId", equalTo(orgA.toString()))
            .body("memberships", hasSize(1));
    }

    @Test
    void SEC01_directCallNamingAnotherOrganizationIsNotFound() {
        expect404(me(ISSUER.accessToken(subjectA), orgB.toString()));
    }

    @Test
    void SEC01_suspendedMembershipIsNotFound() throws SQLException {
        admin("UPDATE fleetops.membership SET status = 'suspended' WHERE id = ?", membershipA);
        expect404(me(ISSUER.accessToken(subjectA), orgA.toString()));
        me(ISSUER.accessToken(subjectA), null).then().statusCode(200).body("memberships", hasSize(0));
    }

    @Test
    void SEC01_removedMembershipIsNotFound() throws SQLException {
        admin("UPDATE fleetops.membership SET status = 'removed' WHERE id = ?", membershipA);
        expect404(me(ISSUER.accessToken(subjectA), orgA.toString()));
    }

    @Test
    void SEC01_closedOrganizationIsNotFound() throws SQLException {
        admin("UPDATE fleetops.organization SET status = 'closed' WHERE id = ?", orgA);
        expect404(me(ISSUER.accessToken(subjectA), orgA.toString()));
        me(ISSUER.accessToken(subjectA), null).then().statusCode(200).body("memberships", hasSize(0));
    }

    @Test
    void SEC01_malformedOrganizationHeaderIsNotFound() {
        expect404(me(ISSUER.accessToken(subjectA), "not-a-uuid"));
        expect404(me(ISSUER.accessToken(subjectA), "' OR 1=1 --"));
    }

    @Test
    void SEC01_everyRefusalLooksTheSame() {
        String foreign = me(ISSUER.accessToken(subjectA), orgB.toString()).then().statusCode(404).extract().asString();
        String unknown = me(ISSUER.accessToken(subjectA), UUID.randomUUID().toString()).then().statusCode(404).extract().asString();
        assertThat(foreign).isEqualTo(unknown);
    }

    // ---- deny by default (SEC-07) -------------------------------------------------------------

    @Test
    void SEC07_routesAreDeniedByDefault() {
        String token = ISSUER.accessToken(subjectA);
        given().header("Authorization", "Bearer " + token).when().get("/api/v1/organizations").then().statusCode(403);
        given().header("Authorization", "Bearer " + token).when().post("/api/v1/me").then().statusCode(403);
        given().header("Authorization", "Bearer " + token).when().get("/actuator/env").then().statusCode(403);
        given().when().get("/actuator/health").then().statusCode(200);
    }

    // ---- helpers ------------------------------------------------------------------------------

    private static Response me(String token, String organization) {
        var request = given().header("Authorization", "Bearer " + token);
        if (organization != null) {
            request = request.header(HEADER, organization);
        }
        return request.when().get("/api/v1/me");
    }

    private static void expect401(Response response) {
        response.then().statusCode(401)
            .header("WWW-Authenticate", "Bearer")
            .contentType("application/problem+json")
            .body(not(containsString("Exception")));
    }

    private static void expect404(Response response) {
        response.then().statusCode(404).body(not(containsString("Exception")));
    }

    private UUID organization(String slug, String name) throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, ?)", id, slug, name);
        return id;
    }

    private UUID person(String subject) throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.user_account (id, email, display_name) VALUES (?, ?, 'Synthetic Person')",
                id, subject.replace("|", "-") + "@example.test");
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

    /** Synthetic seed data written as the database administrator, the way the operator script does. */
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
