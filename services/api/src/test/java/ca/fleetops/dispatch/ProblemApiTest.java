package ca.fleetops.dispatch;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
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

/** WF-04 A4 (#142; DSP-11, FIN-02, K-16): problems, disputes and billing holds on a load. Synthetic data only. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProblemApiTest extends PostgresIntegrationTest {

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
    private String managerA;
    private String accountingA;
    private String driverA;
    private String dispatcherB;
    private UUID dispatcherMemberA;
    private UUID accountingMemberA;
    private UUID dispatcherMemberB;

    @BeforeEach
    void syntheticCarriers() throws SQLException {
        RestAssured.port = port;
        orgA = organization();
        orgB = organization();
        dispatcherA = "auth0|prb-disp-" + shortId();
        managerA = "auth0|prb-mgr-" + shortId();
        accountingA = "auth0|prb-acc-" + shortId();
        driverA = "auth0|prb-drv-" + shortId();
        dispatcherB = "auth0|prb-b-" + shortId();
        dispatcherMemberA = member(orgA, person(dispatcherA), "dispatcher");
        member(orgA, person(managerA), "manager");
        accountingMemberA = member(orgA, person(accountingA), "accounting");
        member(orgA, person(driverA), "driver");
        dispatcherMemberB = member(orgB, person(dispatcherB), "dispatcher");
    }

    @Test
    void DSP11_aProblemHasAnExplicitBillingImpactAResponsiblePersonEvidenceAndFullHistory() throws SQLException {
        UUID load = load(orgA, dispatcherMemberA, "PRB-1");
        UUID receipt = storedDocument(orgA, load, "lumper_receipt", dispatcherMemberA);
        Map<String, Object> opening = opening("customer_dispute", "critical", "hold", accountingMemberA, "Customer disputes the lumper fee");
        opening.put("evidenceDocumentId", receipt.toString());
        JsonPath opened = open(dispatcherA, orgA, load, opening).then().statusCode(201).extract().jsonPath();
        String id = opened.getString("problemId");
        assertThat(opened.getString("status")).isEqualTo("open");
        assertThat(opened.getString("billingImpact")).isEqualTo("hold");
        assertThat(opened.getString("responsibleMembershipId")).isEqualTo(accountingMemberA.toString());
        assertThat(opened.getString("evidenceDocumentId")).isEqualTo(receipt.toString());
        assertThat(opened.getString("openedBy")).isEqualTo(dispatcherMemberA.toString());
        assertThat(opened.getString("openedAt")).isNotNull();
        assertThat(opened.getString("closedAt")).isNull();
        assertThat(opened.getInt("version")).isEqualTo(1);

        Map<String, Object> change = change(1, "high", "hold", dispatcherMemberA, "Customer disputes the lumper fee; asked for the receipt");
        JsonPath changed = write(accountingA, orgA, "PUT", "/api/v1/loads/" + load + "/problems/" + id, change).then().statusCode(200)
                .extract().jsonPath();
        assertThat(changed.getInt("version")).isEqualTo(2);
        assertThat(changed.getString("responsibleMembershipId")).isEqualTo(dispatcherMemberA.toString());

        JsonPath resolved = write(accountingA, orgA, "POST", "/api/v1/loads/" + load + "/problems/" + id + "/resolve",
                Map.of("expectedVersion", 2, "text", "Customer accepted the receipt")).then().statusCode(200).extract().jsonPath();
        assertThat(resolved.getString("status")).isEqualTo("resolved");
        assertThat(resolved.getString("resolution")).isEqualTo("Customer accepted the receipt");
        assertThat(resolved.getString("closedAt")).isNotNull();

        JsonPath detail = as(managerA, orgA).get("/api/v1/loads/" + load + "/problems/" + id).then().statusCode(200).extract().jsonPath();
        assertThat(detail.getList("history.version", Integer.class)).containsExactly(1, 2, 3);
        assertThat(detail.getList("history.status", String.class)).containsExactly("open", "open", "resolved");
        assertThat(detail.getList("history.priority", String.class)).containsExactly("critical", "high", "high");
        assertThat(detail.getList("history.changedBy", String.class)).containsExactly(dispatcherMemberA.toString(),
                accountingMemberA.toString(), accountingMemberA.toString());
        // A closed problem never changes again.
        assertThat(write(accountingA, orgA, "PUT", "/api/v1/loads/" + load + "/problems/" + id, change(3, "normal", "hold",
                dispatcherMemberA, "Late edit")).then().statusCode(409).extract().<String>path("code")).isEqualTo("invalid-transition");
        assertThat(count("SELECT count(*) FROM fleetops.audit_event WHERE action = 'problem.changed' AND target_id = ?",
                UUID.fromString(id))).isEqualTo(3);
        assertThat(as(dispatcherA, orgA).get("/api/v1/loads/" + load + "/problems").then().statusCode(200).extract().jsonPath()
                .getList("problemId", String.class)).containsExactly(id);
    }

    @Test
    void DSP11_wrongInputStaleVersionsAndForeignReferencesAreRefused() throws SQLException {
        UUID load = load(orgA, dispatcherMemberA, "PRB-2");
        UUID otherLoad = load(orgA, dispatcherMemberA, "PRB-3");
        UUID otherLoadsDocument = storedDocument(orgA, otherLoad, "bol", dispatcherMemberA);
        Map<String, Object> noImpact = opening("delay", "normal", null, dispatcherMemberA, "Late at the shipper");
        assertThat(open(dispatcherA, orgA, load, noImpact).then().statusCode(400).extract().<String>path("code")).isEqualTo("invalid-problem");
        assertThat(open(dispatcherA, orgA, load, opening("weather", "normal", "none", dispatcherMemberA, "Snow")).then().statusCode(400)
                .extract().<String>path("code")).isEqualTo("invalid-problem");
        assertThat(open(dispatcherA, orgA, load, opening("delay", "normal", "none", dispatcherMemberA, "  ")).then().statusCode(400)
                .extract().<String>path("code")).isEqualTo("invalid-problem");
        // Someone from another company can't be made responsible; another load's document isn't evidence.
        assertThat(open(dispatcherA, orgA, load, opening("delay", "normal", "none", dispatcherMemberB, "Late")).then().statusCode(400)
                .extract().<String>path("code")).isEqualTo("invalid-responsible");
        Map<String, Object> wrongEvidence = opening("delay", "normal", "none", dispatcherMemberA, "Late");
        wrongEvidence.put("evidenceDocumentId", otherLoadsDocument.toString());
        open(dispatcherA, orgA, load, wrongEvidence).then().statusCode(404);
        assertThat(count("SELECT count(*) FROM fleetops.load_problem WHERE load_id = ?", load)).isZero();

        String id = open(dispatcherA, orgA, load, opening("delay", "normal", "none", dispatcherMemberA, "Late at the shipper")).then()
                .statusCode(201).extract().path("problemId");
        String base = "/api/v1/loads/" + load + "/problems/" + id;
        assertThat(write(dispatcherA, orgA, "PUT", base, change(7, "high", "none", dispatcherMemberA, "x")).then().statusCode(409)
                .extract().<String>path("code")).isEqualTo("stale-version");
        assertThat(write(dispatcherA, orgA, "POST", base + "/resolve", Map.of("expectedVersion", 1)).then().statusCode(400)
                .extract().<String>path("code")).isEqualTo("invalid-resolution");
        assertThat(write(dispatcherA, orgA, "POST", base + "/cancel", Map.of("expectedVersion", 1, "text", "")).then().statusCode(400)
                .extract().<String>path("code")).isEqualTo("invalid-reason");
        // A driver can't manage problems from the office API yet (v0.3 driver app).
        open(driverA, orgA, load, opening("delay", "normal", "none", dispatcherMemberA, "Late")).then().statusCode(403);
        JsonPath cancelled = write(dispatcherA, orgA, "POST", base + "/cancel", Map.of("expectedVersion", 1, "text", "Opened on the wrong load"))
                .then().statusCode(200).extract().jsonPath();
        assertThat(cancelled.getString("status")).isEqualTo("cancelled");
        assertThat(cancelled.getString("reason")).isEqualTo("Opened on the wrong load");
    }

    @Test
    void FIN02_releasingABillingHoldNeedsTheOverridePermissionAndAReasonAndKeepsTheProblemOpen() throws SQLException {
        UUID load = load(orgA, dispatcherMemberA, "PRB-4");
        String id = open(dispatcherA, orgA, load, opening("rate_dispute", "critical", "hold", accountingMemberA, "Rate below confirmation"))
                .then().statusCode(201).extract().path("problemId");
        String base = "/api/v1/loads/" + load + "/problems/" + id;
        // Editing can't quietly drop the hold.
        assertThat(write(dispatcherA, orgA, "PUT", base, change(1, "critical", "none", accountingMemberA, "Rate below confirmation"))
                .then().statusCode(409).extract().<String>path("code")).isEqualTo("use-release-hold");
        write(dispatcherA, orgA, "POST", base + "/release-hold", Map.of("expectedVersion", 1, "text", "Not mine to release"))
                .then().statusCode(403);
        assertThat(write(managerA, orgA, "POST", base + "/release-hold", Map.of("expectedVersion", 1)).then().statusCode(400)
                .extract().<String>path("code")).isEqualTo("invalid-reason");
        JsonPath released = write(managerA, orgA, "POST", base + "/release-hold",
                Map.of("expectedVersion", 1, "text", "Bill the agreed part now; dispute stays open")).then().statusCode(200).extract().jsonPath();
        assertThat(released.getString("status")).isEqualTo("open");
        assertThat(released.getString("billingImpact")).isEqualTo("none");
        assertThat(released.getString("reason")).isEqualTo("Bill the agreed part now; dispute stays open");
        assertThat(write(managerA, orgA, "POST", base + "/release-hold", Map.of("expectedVersion", 2, "text", "Again")).then()
                .statusCode(409).extract().<String>path("code")).isEqualTo("no-billing-hold");
        // Putting the hold back is an ordinary edit; the earlier release reason isn't carried into the new version.
        JsonPath held = write(dispatcherA, orgA, "PUT", base, change(2, "critical", "hold", accountingMemberA, "Customer withdrew the agreement"))
                .then().statusCode(200).extract().jsonPath();
        assertThat(held.getString("billingImpact")).isEqualTo("hold");
        assertThat(held.getString("reason")).isNull();
        assertThat(texts("SELECT details->>'code' FROM fleetops.audit_event WHERE action = 'problem.changed' AND target_id = ?::uuid "
                + "ORDER BY occurred_at, id", id)).containsExactly("open", "hold_released", "hold_set");
    }

    @Test
    void SEC06_anotherCompanyCannotSeeOrChangeTheseProblems() throws SQLException {
        UUID load = load(orgA, dispatcherMemberA, "PRB-5");
        String id = open(dispatcherA, orgA, load, opening("breakdown", "high", "none", dispatcherMemberA, "Tractor down")).then()
                .statusCode(201).extract().path("problemId");
        as(dispatcherB, orgB).get("/api/v1/loads/" + load + "/problems").then().statusCode(404);
        as(dispatcherB, orgB).get("/api/v1/loads/" + load + "/problems/" + id).then().statusCode(404);
        write(dispatcherB, orgB, "POST", "/api/v1/loads/" + load + "/problems/" + id + "/resolve",
                Map.of("expectedVersion", 1, "text", "Not yours")).then().statusCode(404);
        assertThat(texts("SELECT status FROM fleetops.load_problem WHERE id = ?::uuid", id)).containsExactly("open");
    }

    @Test
    void CR14_theSameOpeningSentTwiceMakesOneProblem() throws SQLException {
        UUID load = load(orgA, dispatcherMemberA, "PRB-6");
        UUID key = UUID.randomUUID();
        Map<String, Object> opening = opening("shortage", "high", "hold", dispatcherMemberA, "Two pallets short");
        Response first = as(dispatcherA, orgA).header("Idempotency-Key", key.toString()).contentType(ContentType.JSON).body(opening)
                .post("/api/v1/loads/" + load + "/problems");
        Response retry = as(dispatcherA, orgA).header("Idempotency-Key", key.toString()).contentType(ContentType.JSON).body(opening)
                .post("/api/v1/loads/" + load + "/problems");
        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(retry.statusCode()).isEqualTo(201);
        assertThat(retry.jsonPath().getString("problemId")).isEqualTo(first.jsonPath().getString("problemId"));
        assertThat(count("SELECT count(*) FROM fleetops.load_problem WHERE load_id = ?", load)).isEqualTo(1);
    }

    // ---- helpers -----------------------------------------------------------------------------

    private static Map<String, Object> opening(String type, String priority, String impact, UUID responsible, String summary) {
        Map<String, Object> body = new HashMap<>();
        body.put("type", type);
        body.put("priority", priority);
        if (impact != null) {
            body.put("billingImpact", impact);
        }
        body.put("responsibleMembershipId", responsible.toString());
        body.put("summary", summary);
        return body;
    }

    private static Map<String, Object> change(int version, String priority, String impact, UUID responsible, String summary) {
        Map<String, Object> body = new HashMap<>();
        body.put("expectedVersion", version);
        body.put("priority", priority);
        body.put("billingImpact", impact);
        body.put("responsibleMembershipId", responsible.toString());
        body.put("summary", summary);
        return body;
    }

    private static Response open(String subject, UUID org, UUID load, Map<String, Object> body) {
        return write(subject, org, "POST", "/api/v1/loads/" + load + "/problems", body);
    }

    private static Response write(String subject, UUID org, String method, String path, Map<String, Object> body) {
        var request = as(subject, org).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON).body(body);
        return method.equals("PUT") ? request.put(path) : request.post(path);
    }

    private static io.restassured.specification.RequestSpecification as(String subject, UUID org) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, org.toString());
    }

    /** A synthetic planned load with a pickup and a delivery. */
    private static UUID load(UUID org, UUID maker, String reference) throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement("""
                WITH o AS (INSERT INTO fleetops.freight_order (organization_id, reference, created_by_membership)
                           VALUES (?, ?, ?) RETURNING organization_id, id),
                     l AS (INSERT INTO fleetops.freight_load (organization_id, order_id)
                           SELECT organization_id, id FROM o RETURNING organization_id, id)
                INSERT INTO fleetops.load_stop (organization_id, load_id, sequence, stop_type, location_label)
                SELECT l.organization_id, l.id, s.seq, s.kind, 'Synthetic place' FROM l,
                       (VALUES (1, 'pickup'), (2, 'delivery')) AS s (seq, kind)
                RETURNING load_id""")) {
            s.setObject(1, org);
            s.setString(2, reference + "-" + shortId());
            s.setObject(3, maker);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    /** A synthetic stored document (as the documents module stores a file that passed the virus scan). */
    private static UUID storedDocument(UUID org, UUID load, String type, UUID uploader) throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.document (id, organization_id, load_id, document_type, version, content_type, size_bytes, sha256, "
                + "file_name, storage_key, uploaded_by_membership) VALUES (?, ?, ?, ?, 1, 'application/pdf', 10, ?, 'synthetic.pdf', ?, ?)",
                id, org, load, type, "0".repeat(64), org + "/" + load + "/" + id, uploader);
        return id;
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

    private static List<String> texts(String sql, String param) throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setString(1, param);
            try (ResultSet rs = s.executeQuery()) {
                List<String> out = new java.util.ArrayList<>();
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
                return out;
            }
        }
    }

    private static UUID organization() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "prb-" + shortId());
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
