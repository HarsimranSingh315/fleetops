package ca.fleetops.platform.security;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import ca.fleetops.platform.authorization.AccessInventory;
import ca.fleetops.testsupport.PostgresIntegrationTest;
import ca.fleetops.testsupport.TestIssuer;
import io.restassured.RestAssured;
import io.restassured.response.Response;

/**
 * FND-17 (#21), SEC-14: the header scan for the API. Every endpoint is called the way an attacker would
 * (no token, a foreign organization) and the way a member would, plus framework and unknown paths. Every
 * answer, errors included, must carry the security headers with exactly the expected values (written by
 * hand). SEC-14 also: a reserved slug is refused by the database. Synthetic data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SecurityHeadersTest extends PostgresIntegrationTest {

    private static final TestIssuer ISSUER = new TestIssuer();

    @DynamicPropertySource
    static void identity(DynamicPropertyRegistry registry) {
        registry.add("fleetops.security.environment", () -> "test");
        registry.add("fleetops.security.issuer", () -> TestIssuer.ISSUER);
        registry.add("fleetops.security.audience", () -> TestIssuer.AUDIENCE);
        registry.add("fleetops.security.jwk-set-uri", ISSUER::jwkSetUri);
    }

    @Autowired
    AccessInventory inventory;

    @LocalServerPort
    int port;

    @Test
    void SEC14_everyApiAnswerCarriesTheSecurityHeaders() throws SQLException {
        RestAssured.port = port;
        UUID org = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", org, "sh-" + shortId());
        String owner = "auth0|sh-" + shortId();
        UUID user = UUID.randomUUID();
        admin("INSERT INTO fleetops.user_account (id, email, display_name) VALUES (?, ?, 'Synthetic Person')", user, user + "@example.test");
        admin("INSERT INTO fleetops.external_identity (issuer, subject, user_id) VALUES (?, ?, ?)", TestIssuer.ISSUER, owner, user);
        UUID membership = UUID.randomUUID();
        admin("INSERT INTO fleetops.membership (id, organization_id, user_id) VALUES (?, ?, ?)", membership, org, user);
        admin("INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, 'owner')", org, membership);
        String token = ISSUER.accessToken(owner);

        List<String> problems = new ArrayList<>();
        List<Integer> statuses = new ArrayList<>();
        for (AccessInventory.Endpoint endpoint : inventory.endpoints()) {
            // Every path variable ({id}, {stopId}, ...) gets a random id.
            String path = endpoint.path().replaceAll("\\{[^}/]+}", UUID.randomUUID().toString());
            // Without a token, as the owner in their organization, and naming another organization.
            check(problems, statuses, endpoint.key() + " anonymous", given(), endpoint.method(), path);
            check(problems, statuses, endpoint.key() + " member",
                    given().auth().oauth2(token).header("FleetOps-Organization", org.toString()).contentType("application/json").body("{}"),
                    endpoint.method(), path);
            check(problems, statuses, endpoint.key() + " foreign organization",
                    given().auth().oauth2(token).header("FleetOps-Organization", UUID.randomUUID().toString()), endpoint.method(), path);
        }
        check(problems, statuses, "health", given(), "GET", "/actuator/health");
        check(problems, statuses, "unknown path", given().auth().oauth2(token), "GET", "/api/v1/no-such-thing");
        check(problems, statuses, "bad token", given().auth().oauth2("not-a-token"), "GET", "/api/v1/me");

        assertThat(problems).isEmpty();
        assertThat(statuses).as("the scan covered success and error answers").contains(200, 401, 403, 404);
    }

    @Test
    void SEC14_reservedSlugsAreRefused() throws SQLException {
        for (String slug : List.of("admin", "api", "www", "app", "mail", "auth", "login", "status", "support", "help", "docs",
                "security", "billing", "fleetops")) {
            try (Connection c = connectAsAdministrator(); Statement s = c.createStatement()) {
                SQLException refused = org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> s.execute(
                        "INSERT INTO fleetops.organization (slug, name) VALUES ('" + slug + "', 'Synthetic Carrier')"), slug);
                assertThat(refused.getSQLState()).as(slug).isEqualTo("23514");
                assertThat(refused.getMessage()).contains("organization_slug_not_reserved");
            }
        }
        // Names that merely contain a reserved word are fine.
        admin("INSERT INTO fleetops.organization (slug, name) VALUES (?, 'Synthetic Carrier')", "admin-freight-" + shortId());
    }

    private static void check(List<String> problems, List<Integer> statuses, String label,
            io.restassured.specification.RequestSpecification request, String method, String path) {
        Response response = request.request(method, path);
        statuses.add(response.statusCode());
        expect(problems, label, response, "X-Content-Type-Options", "nosniff");
        expect(problems, label, response, "X-Frame-Options", "DENY");
        expect(problems, label, response, "Content-Security-Policy",
                "default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
        expect(problems, label, response, "Referrer-Policy", "no-referrer");
        expect(problems, label, response, "Permissions-Policy", "camera=(), microphone=(), geolocation=(), payment=(), usb=()");
        expect(problems, label, response, "Cross-Origin-Opener-Policy", "same-origin");
        expect(problems, label, response, "Cross-Origin-Resource-Policy", "same-origin");
        String cache = response.header("Cache-Control");
        if (cache == null || !cache.contains("no-store")) {
            problems.add(label + " (" + response.statusCode() + "): Cache-Control without no-store: " + cache);
        }
    }

    private static void expect(List<String> problems, String label, Response response, String header, String value) {
        String actual = response.header(header);
        if (!value.equals(actual)) {
            problems.add(label + " (" + response.statusCode() + "): " + header + " = " + actual);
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
