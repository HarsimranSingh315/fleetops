package ca.fleetops.platform.tenancy;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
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
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;

/**
 * FND-14 (#18) acceptance for PLT-05 through the HTTP API: a suspended organization can sign in and read
 * but every write is refused with 403 {@code organization-suspended}, leaving included; reactivation
 * restores writes; a closed organization is unreachable (404). Expected results are written by hand.
 * Synthetic data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OrganizationLifecycleApiTest extends PostgresIntegrationTest {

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

    @LocalServerPort
    int port;

    private UUID org;
    private String owner;
    private UUID ownerMembership;
    private String dispatcher;
    private UUID dispatcherMembership;

    @BeforeEach
    void syntheticData() throws SQLException {
        RestAssured.port = port;
        org = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", org, "lc-" + shortId());
        owner = "auth0|" + shortId();
        ownerMembership = member(person(owner), "owner");
        dispatcher = "auth0|" + shortId();
        dispatcherMembership = member(person(dispatcher), "dispatcher");
    }

    @Test
    void PLT05_suspendedOrganizationCanReadButNotWrite() throws SQLException {
        setStatus("suspended");

        as(owner).get("/api/v1/me").then().statusCode(200)
                .body("memberships[0].organizationStatus", equalTo("suspended"));
        as(owner).get("/api/v1/memberships").then().statusCode(200);
        as(owner).get("/api/v1/invitations").then().statusCode(200);

        suspended(as(owner).contentType(ContentType.JSON)
                .body(Map.of("email", "x-" + shortId() + "@example.test", "roles", List.of("dispatcher")))
                .post("/api/v1/invitations"));
        suspended(as(owner).contentType(ContentType.JSON).body(Map.of("roles", List.of("manager")))
                .patch("/api/v1/memberships/" + dispatcherMembership + "/roles"));
        suspended(as(owner).delete("/api/v1/memberships/" + dispatcherMembership));
        assertCount("SELECT count(*) FROM fleetops.invitation WHERE organization_id = ?", 0);
        assertCount("SELECT count(*) FROM fleetops.membership_role WHERE membership_id = ? AND role = 'dispatcher'",
                dispatcherMembership, 1);
    }

    @Test
    void PLT05_leavingASuspendedOrganizationIsRefused() throws SQLException {
        setStatus("suspended");
        suspended(as(dispatcher).delete("/api/v1/memberships/" + dispatcherMembership));
        assertCount("SELECT count(*) FROM fleetops.membership WHERE id = ? AND status = 'active'", dispatcherMembership, 1);
    }

    @Test
    void PLT05_acceptingAnInvitationIntoASuspendedOrganizationIsRefused() throws SQLException {
        String token = "T".repeat(11) + shortId() + shortId() + shortId() + shortId();
        admin("INSERT INTO fleetops.invitation (id, organization_id, email, roles, token_hash, invited_by_membership, expires_at) "
                + "VALUES (?, ?, ?, '{dispatcher}', ?, ?, now() + interval '1 day')",
                UUID.randomUUID(), org, "joiner@example.test", sha256(token), ownerMembership);
        setStatus("suspended");
        String joiner = "auth0|joiner-" + shortId();
        ISSUER.setUserInfo(joiner, "joiner@example.test", true);

        Response accept = given().auth().oauth2(ISSUER.accessToken(joiner)).contentType(ContentType.JSON)
                .body(Map.of("token", token)).post("/api/v1/invitations/accept");
        accept.then().statusCode(403).body("code", equalTo("organization-suspended"));
        assertCount("SELECT count(*) FROM fleetops.invitation WHERE organization_id = ? AND status = 'pending'", 1);
    }

    @Test
    void PLT05_anInvitationIntoAClosedOrganizationIsNotValid() throws SQLException {
        String token = "C".repeat(11) + shortId() + shortId() + shortId() + shortId();
        admin("INSERT INTO fleetops.invitation (id, organization_id, email, roles, token_hash, invited_by_membership, expires_at) "
                + "VALUES (?, ?, ?, '{dispatcher}', ?, ?, now() + interval '1 day')",
                UUID.randomUUID(), org, "late@example.test", sha256(token), ownerMembership);
        setStatus("closed");
        String late = "auth0|late-" + shortId();
        ISSUER.setUserInfo(late, "late@example.test", true);
        given().auth().oauth2(ISSUER.accessToken(late)).contentType(ContentType.JSON)
                .body(Map.of("token", token)).post("/api/v1/invitations/accept")
                .then().statusCode(404).body("code", equalTo("invitation-not-valid"));
    }

    @Test
    void PLT05_reactivationAllowsWritesAgain() throws SQLException {
        setStatus("suspended");
        setStatus("active");
        as(owner).get("/api/v1/me").then().statusCode(200).body("memberships[0].organizationStatus", equalTo("active"));
        as(owner).contentType(ContentType.JSON).body(Map.of("roles", List.of("manager")))
                .patch("/api/v1/memberships/" + dispatcherMembership + "/roles").then().statusCode(200);
    }

    @Test
    void PLT05_closedOrganizationIsUnreachable() throws SQLException {
        setStatus("closed");
        as(owner).get("/api/v1/me").then().statusCode(404);
        as(owner).get("/api/v1/memberships").then().statusCode(404);
        as(owner).delete("/api/v1/memberships/" + dispatcherMembership).then().statusCode(404);
    }

    // ---- helpers ------------------------------------------------------------------------------

    private static void suspended(Response response) {
        response.then().statusCode(403)
                .body("code", equalTo("organization-suspended"))
                .body("detail", equalTo("This organization is suspended. You can sign in and view, but not change anything. Contact FleetOps."));
    }

    private RequestSpecification as(String subject) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, org.toString());
    }

    /** As the operator script does: an operator login acting as fleetops_operator. */
    private void setStatus(String status) throws SQLException {
        try (Connection c = connectAsAdministrator()) {
            try (Statement s = c.createStatement()) {
                s.execute("SET ROLE fleetops_operator");
            }
            try (PreparedStatement p = c.prepareStatement("SELECT fleetops.set_organization_status(?, ?, 'synthetic test')")) {
                p.setObject(1, org);
                p.setString(2, status);
                p.executeQuery().close();
            }
        }
    }

    private void assertCount(String sql, long expected) throws SQLException {
        assertCount(sql, org, expected);
    }

    private static void assertCount(String sql, Object param, long expected) throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setObject(1, param);
            try (var rs = s.executeQuery()) {
                rs.next();
                assertThat(rs.getLong(1)).isEqualTo(expected);
            }
        }
    }

    private UUID person(String subject) throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.user_account (id, email, display_name) VALUES (?, ?, 'Synthetic Person')",
                id, subject.replace("|", "-") + "@example.test");
        admin("INSERT INTO fleetops.external_identity (issuer, subject, user_id) VALUES (?, ?, ?)", TestIssuer.ISSUER, subject, id);
        return id;
    }

    private UUID member(UUID user, String role) throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.membership (id, organization_id, user_id) VALUES (?, ?, ?)", id, org, user);
        admin("INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, ?)", org, id, role);
        return id;
    }

    private static String sha256(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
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
