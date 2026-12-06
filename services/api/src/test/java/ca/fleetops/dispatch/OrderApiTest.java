package ca.fleetops.dispatch;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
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
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;

/**
 * WF-01 (#81, ADR-0009), through the HTTP API with real PostgreSQL: a dispatcher in organization A creates
 * an order with its load and stops in one save and finds it on the board; organization B can't see or open
 * it; a retry creates nothing more. Synthetic data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OrderApiTest extends PostgresIntegrationTest {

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
    private String dispatcherA;
    private String dispatcherB;

    @BeforeEach
    void twoSyntheticCarriers() throws SQLException {
        RestAssured.port = port;
        orgA = organization();
        orgB = organization();
        dispatcherA = "auth0|wf01-a-" + shortId();
        dispatcherB = "auth0|wf01-b-" + shortId();
        member(orgA, person(dispatcherA), "dispatcher");
        member(orgB, person(dispatcherB), "dispatcher");
    }

    @Test
    void DSP02_dispatcherCreatesAConfirmedOrderWithItsPlannedLoadAndStopsInOneSave() throws SQLException {
        Response created = create(dispatcherA, orgA, UUID.randomUUID(), order("SYN-1001", "Calgary yard", "Red Deer DC"));
        assertThat(created.statusCode()).isEqualTo(201);
        JsonPath load = created.jsonPath();
        assertThat(load.getString("orderReference")).isEqualTo("SYN-1001");
        assertThat(load.getString("orderStatus")).isEqualTo("confirmed");
        assertThat(load.getString("status")).isEqualTo("planned");
        assertThat(load.getList("stops.sequence", Integer.class)).containsExactly(1, 2);
        assertThat(load.getList("stops.type", String.class)).containsExactly("pickup", "delivery");
        assertThat(load.getList("stops.locationLabel", String.class)).containsExactly("Calgary yard", "Red Deer DC");

        assertThat(count("SELECT count(*) FROM fleetops.freight_order WHERE organization_id = ?", orgA)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM fleetops.freight_load WHERE organization_id = ?", orgA)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM fleetops.load_stop WHERE organization_id = ?", orgA)).isEqualTo(2);
        // SEC-08: the creation is audited, with IDs only (no reference, no locations).
        assertThat(count("""
                SELECT count(*) FROM fleetops.audit_event e JOIN fleetops.freight_order o ON o.id = e.target_id
                WHERE e.organization_id = ? AND e.action = 'order.created' AND e.actor_kind = 'person'
                  AND e.target_type = 'freight_order' AND e.details = '{}'""", orgA)).isEqualTo(1);
    }

    @Test
    void CR14_retryingTheSaveWithTheSameKeyCreatesOneOrderAndOneLoad() throws SQLException {
        UUID key = UUID.randomUUID();
        Map<String, Object> body = order("SYN-RETRY", "Calgary yard", "Edmonton DC");
        Response first = create(dispatcherA, orgA, key, body);
        Response retry = create(dispatcherA, orgA, key, body);
        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(retry.statusCode()).isEqualTo(201);
        assertThat(retry.header("Idempotent-Replay")).isEqualTo("true");
        assertThat(retry.jsonPath().getString("loadId")).isEqualTo(first.jsonPath().getString("loadId"));
        assertThat(count("SELECT count(*) FROM fleetops.freight_order WHERE organization_id = ?", orgA)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM fleetops.freight_load WHERE organization_id = ?", orgA)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM fleetops.load_stop WHERE organization_id = ?", orgA)).isEqualTo(2);
    }

    @Test
    void DSP07_theBoardShowsOnlyTheSelectedOrganizationsLoadsNewestFirst() {
        create(dispatcherA, orgA, UUID.randomUUID(), order("SYN-A1", "Yard A", "Dock A"));
        create(dispatcherA, orgA, UUID.randomUUID(), order("SYN-A2", "Yard A", "Dock A2"));
        create(dispatcherB, orgB, UUID.randomUUID(), order("SYN-B1", "Yard B", "Dock B"));

        JsonPath boardA = board(dispatcherA, orgA);
        assertThat(boardA.getList("orderReference", String.class)).containsExactly("SYN-A2", "SYN-A1");
        assertThat(boardA.getList("stops[0].locationLabel", String.class)).containsExactly("Yard A", "Dock A2");
        assertThat(board(dispatcherB, orgB).getList("orderReference", String.class)).containsExactly("SYN-B1");
    }

    @Test
    void SEC06_anotherOrganizationCannotOpenOrSeeALoad() {
        String loadA = create(dispatcherA, orgA, UUID.randomUUID(), order("SYN-PRIVATE", "Yard A", "Dock A"))
                .jsonPath().getString("loadId");
        // B's dispatcher, working in B, with A's load id: not found (never 403, never data).
        assertThat(given().auth().oauth2(ISSUER.accessToken(dispatcherB)).header(HEADER, orgB.toString())
                .get("/api/v1/loads/" + loadA).statusCode()).isEqualTo(404);
        // B's dispatcher naming A in the header: refused as not found.
        assertThat(given().auth().oauth2(ISSUER.accessToken(dispatcherB)).header(HEADER, orgA.toString())
                .get("/api/v1/loads").statusCode()).isEqualTo(404);
        assertThat(board(dispatcherB, orgB).getList("orderReference", String.class)).doesNotContain("SYN-PRIVATE");
        // A's own dispatcher can open it.
        assertThat(given().auth().oauth2(ISSUER.accessToken(dispatcherA)).header(HEADER, orgA.toString())
                .get("/api/v1/loads/" + loadA).jsonPath().getString("orderReference")).isEqualTo("SYN-PRIVATE");
    }

    @Test
    void DSP02_referencesAreUniquePerOrganizationIgnoringCase() throws SQLException {
        assertThat(create(dispatcherA, orgA, UUID.randomUUID(), order("SYN-DUP", "Yard", "Dock")).statusCode()).isEqualTo(201);
        Response again = create(dispatcherA, orgA, UUID.randomUUID(), order("syn-dup", "Yard", "Dock"));
        assertThat(again.statusCode()).isEqualTo(409);
        assertThat(again.jsonPath().getString("code")).isEqualTo("reference-taken");
        // Another organization may use the same reference.
        assertThat(create(dispatcherB, orgB, UUID.randomUUID(), order("SYN-DUP", "Yard", "Dock")).statusCode()).isEqualTo(201);
        assertThat(count("SELECT count(*) FROM fleetops.freight_order WHERE organization_id = ?", orgA)).isEqualTo(1);
    }

    @Test
    void DSP02_invalidOrdersAreRefusedWithAClearCodeAndCreateNothing() throws SQLException {
        List<Object[]> cases = new ArrayList<>();
        cases.add(new Object[] {order("", "Yard", "Dock"), "invalid-reference"});
        cases.add(new Object[] {order("x".repeat(41), "Yard", "Dock"), "invalid-reference"});
        cases.add(new Object[] {order("SYN-BAD", "", "Dock"), "invalid-location"});
        cases.add(new Object[] {Map.of("reference", "SYN-BAD", "stops", List.of(stop("pickup", "Yard"))), "invalid-stops"});
        cases.add(new Object[] {Map.of("reference", "SYN-BAD", "stops", List.of(stop("delivery", "Dock"), stop("pickup", "Yard"))),
                "invalid-stops"});
        cases.add(new Object[] {Map.of("reference", "SYN-BAD", "stops", List.of(stop("pickup", "Yard"), stop("border", "Line"))),
                "invalid-stops"});
        for (Object[] c : cases) {
            Response refused = create(dispatcherA, orgA, UUID.randomUUID(), c[0]);
            assertThat(refused.statusCode()).as("%s", c[0]).isEqualTo(400);
            assertThat(refused.jsonPath().getString("code")).as("%s", c[0]).isEqualTo(c[1]);
        }
        assertThat(count("SELECT count(*) FROM fleetops.freight_order WHERE organization_id = ?", orgA)).isZero();
        assertThat(count("SELECT count(*) FROM fleetops.idempotency_key WHERE organization_id = ?", orgA)).isZero();
    }

    @Test
    void DSP02_viewOnlyRolesSeeTheBoardButCannotCreate() throws SQLException {
        String support = "auth0|wf01-support-" + shortId();
        member(orgA, person(support), "support");
        create(dispatcherA, orgA, UUID.randomUUID(), order("SYN-SEEN", "Yard", "Dock"));
        assertThat(board(support, orgA).getList("orderReference", String.class)).containsExactly("SYN-SEEN");
        assertThat(create(support, orgA, UUID.randomUUID(), order("SYN-NOT", "Yard", "Dock")).statusCode()).isEqualTo(403);
        assertThat(count("SELECT count(*) FROM fleetops.freight_order WHERE organization_id = ?", orgA)).isEqualTo(1);
    }

    // ---- helpers -----------------------------------------------------------------------------

    private Response create(String subject, UUID organization, UUID key, Object body) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, organization.toString())
                .header("Idempotency-Key", key.toString()).contentType(ContentType.JSON).body(body)
                .post("/api/v1/orders");
    }

    private JsonPath board(String subject, UUID organization) {
        Response response = given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, organization.toString())
                .get("/api/v1/loads");
        assertThat(response.statusCode()).isEqualTo(200);
        return response.jsonPath();
    }

    private static Map<String, Object> order(String reference, String pickup, String delivery) {
        return Map.of("reference", reference, "stops", List.of(stop("pickup", pickup), stop("delivery", delivery)));
    }

    private static Map<String, String> stop(String type, String label) {
        return Map.of("type", type, "locationLabel", label);
    }

    private static long count(String sql, UUID param) throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setObject(1, param);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private static UUID organization() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "wf-" + shortId());
        return id;
    }

    private static UUID person(String subject) throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.user_account (id, email, display_name) VALUES (?, ?, 'Synthetic Person')",
                id, subject.replace("|", "-") + "@example.test");
        admin("INSERT INTO fleetops.external_identity (issuer, subject, user_id) VALUES (?, ?, ?)", TestIssuer.ISSUER, subject, id);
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

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
