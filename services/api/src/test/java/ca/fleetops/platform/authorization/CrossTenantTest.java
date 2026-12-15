package ca.fleetops.platform.authorization;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import ca.fleetops.testsupport.FakeClamd;
import ca.fleetops.testsupport.PostgresIntegrationTest;
import ca.fleetops.testsupport.TestIssuer;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;

/**
 * SEC-06 (FND-10 #14, ID-4): for every endpoint, the owner of organization B tries organization A's data.
 * Every endpoint must appear in {@link #CATALOGUE} (written by hand); a new endpoint that isn't listed
 * fails the build. Organization-scoped endpoints are tried two ways: naming A in the organization header,
 * and, where the endpoint takes an id, using A's id while working in B. The answer must be 404 (never
 * 403, never data) and A's data must be unchanged. Synthetic data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CrossTenantTest extends PostgresIntegrationTest {

    private static final TestIssuer ISSUER = new TestIssuer();
    private static final String HEADER = "FleetOps-Organization";

    @DynamicPropertySource
    static void identity(DynamicPropertyRegistry registry) {
        registry.add("fleetops.security.environment", () -> "test");
        registry.add("fleetops.security.issuer", () -> TestIssuer.ISSUER);
        registry.add("fleetops.security.audience", () -> TestIssuer.AUDIENCE);
        registry.add("fleetops.security.jwk-set-uri", ISSUER::jwkSetUri);
        registry.add("fleetops.documents.root", () -> System.getProperty("java.io.tmpdir") + "/fleetops-ct-documents");
        registry.add("fleetops.documents.clamd-port", FakeClamd::port);
    }

    enum Scope {
        /** Works on the selected organization: try A's header, as B's owner. */
        ORGANIZATION,
        /** Works on one of the selected organization's records: also try A's id inside B. */
        ORGANIZATION_RECORD,
        /** Not tied to an organization: the invitation token is the only key (PLT-04 tests cover it). */
        TOKEN
    }

    static final Map<String, Scope> CATALOGUE = new LinkedHashMap<>();
    static {
        CATALOGUE.put("GET /api/v1/me", Scope.ORGANIZATION);
        CATALOGUE.put("GET /api/v1/invitations", Scope.ORGANIZATION);
        CATALOGUE.put("POST /api/v1/invitations", Scope.ORGANIZATION);
        CATALOGUE.put("DELETE /api/v1/invitations/{id}", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/invitations/lookup", Scope.TOKEN);
        CATALOGUE.put("POST /api/v1/invitations/login-setup", Scope.TOKEN);
        CATALOGUE.put("POST /api/v1/invitations/accept", Scope.TOKEN);
        CATALOGUE.put("GET /api/v1/memberships", Scope.ORGANIZATION);
        CATALOGUE.put("PATCH /api/v1/memberships/{id}/roles", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("DELETE /api/v1/memberships/{id}", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/orders", Scope.ORGANIZATION);
        CATALOGUE.put("GET /api/v1/loads", Scope.ORGANIZATION);
        CATALOGUE.put("GET /api/v1/loads/{id}", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/loads/{id}/assignment", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("GET /api/v1/resources/availability", Scope.ORGANIZATION);
        CATALOGUE.put("POST /api/v1/loads/{id}/dispatch", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/loads/{id}/stops/{stopId}/events", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/loads/{id}/documents", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/loads/{id}/receipts", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("GET /api/v1/loads/{id}/documents", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("GET /api/v1/loads/{id}/documents/{documentId}/content", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("GET /api/v1/documents/pods", Scope.ORGANIZATION);
        CATALOGUE.put("GET /api/v1/work/action-required", Scope.ORGANIZATION);
        CATALOGUE.put("PUT /api/v1/loads/{id}/owner", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("GET /api/v1/loads/{id}/owner", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/work/items/{itemId}/assign", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/work/items/{itemId}/claim", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/work/items/{itemId}/release", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("GET /api/v1/work/items/{itemId}/assignment", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("GET /api/v1/work/items/{itemId}/eligible-assignees", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("GET /api/v1/work/people", Scope.ORGANIZATION);
        CATALOGUE.put("GET /api/v1/billing/readiness", Scope.ORGANIZATION);
        CATALOGUE.put("GET /api/v1/customers", Scope.ORGANIZATION);
        CATALOGUE.put("POST /api/v1/customers", Scope.ORGANIZATION);
        CATALOGUE.put("GET /api/v1/customers/{id}", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("PUT /api/v1/customers/{id}", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("GET /api/v1/orders/{id}/customer", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("PUT /api/v1/orders/{id}/customer", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/loads/{id}/charges", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("PUT /api/v1/loads/{id}/charges/{chargeId}", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/loads/{id}/charges/{chargeId}/approve", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/loads/{id}/charges/{chargeId}/reject", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/loads/{id}/charges/{chargeId}/void", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/loads/{id}/charges/{chargeId}/withdraw", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("GET /api/v1/loads/{id}/charges", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("GET /api/v1/loads/{id}/charges/{chargeId}", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/loads/{id}/problems", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("PUT /api/v1/loads/{id}/problems/{problemId}", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/loads/{id}/problems/{problemId}/resolve", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/loads/{id}/problems/{problemId}/cancel", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/loads/{id}/problems/{problemId}/release-hold", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("GET /api/v1/loads/{id}/problems", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("GET /api/v1/loads/{id}/problems/{problemId}", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("GET /api/v1/billing/policy", Scope.ORGANIZATION);
        CATALOGUE.put("PUT /api/v1/billing/policy", Scope.ORGANIZATION);
        CATALOGUE.put("GET /api/v1/orders/{id}/terms", Scope.ORGANIZATION_RECORD);
        CATALOGUE.put("POST /api/v1/orders/{id}/terms", Scope.ORGANIZATION_RECORD);
    }

    @Autowired
    AccessInventory inventory;

    @LocalServerPort
    int port;

    private UUID orgA;
    private UUID orgB;
    private UUID memberA;
    private UUID invitationA;
    private UUID loadA;
    private UUID driverA;
    private UUID truckA;
    private UUID stopA;
    private UUID documentA;
    private UUID customerA;
    private UUID orderA;
    private String ownerB;

    @Test
    void SEC06_everyEndpointIsInTheCrossTenantCatalogue() {
        TreeSet<String> live = new TreeSet<>();
        inventory.endpoints().forEach(e -> live.add(e.key()));
        assertThat(live).as("endpoints missing from CATALOGUE, or catalogue rows without an endpoint")
                .isEqualTo(new TreeSet<>(CATALOGUE.keySet()));
    }

    @TestFactory
    Stream<DynamicTest> SEC06_anotherOrganizationsOwnerGetsNothingFromAnyEndpoint() throws SQLException {
        RestAssured.port = port;
        syntheticOrganizations();
        List<DynamicTest> tests = new ArrayList<>();
        for (AccessInventory.Endpoint endpoint : inventory.endpoints()) {
            Scope scope = CATALOGUE.get(endpoint.key());
            if (scope == null || scope == Scope.TOKEN) {
                continue;
            }
            tests.add(DynamicTest.dynamicTest("SEC06 " + endpoint.key() + " with A's organization header", () -> {
                assertThat(call(endpoint.key(), orgA)).isEqualTo(404);
                assertUnchanged();
            }));
            if (scope == Scope.ORGANIZATION_RECORD) {
                tests.add(DynamicTest.dynamicTest("SEC06 " + endpoint.key() + " with A's id inside B", () -> {
                    assertThat(call(endpoint.key(), orgB)).isEqualTo(404);
                    assertUnchanged();
                }));
            }
        }
        return tests.stream();
    }

    private int call(String endpoint, UUID selected) {
        RequestSpecification request = given().auth().oauth2(ISSUER.accessToken(ownerB)).header(HEADER, selected.toString());
        return switch (endpoint) {
            case "GET /api/v1/me" -> request.get("/api/v1/me").statusCode();
            case "GET /api/v1/invitations" -> request.get("/api/v1/invitations").statusCode();
            case "POST /api/v1/invitations" -> request.contentType(ContentType.JSON)
                    .body(Map.of("email", "x-" + shortId() + "@example.test", "roles", List.of("dispatcher")))
                    .post("/api/v1/invitations").statusCode();
            case "DELETE /api/v1/invitations/{id}" -> request.delete("/api/v1/invitations/" + invitationA).statusCode();
            case "GET /api/v1/memberships" -> request.get("/api/v1/memberships").statusCode();
            case "PATCH /api/v1/memberships/{id}/roles" -> request.contentType(ContentType.JSON)
                    .body(Map.of("roles", List.of("owner"))).patch("/api/v1/memberships/" + memberA + "/roles").statusCode();
            case "DELETE /api/v1/memberships/{id}" -> request.delete("/api/v1/memberships/" + memberA).statusCode();
            case "POST /api/v1/orders" -> request.header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(ContentType.JSON)
                    .body(Map.of("reference", "CT-" + shortId(), "stops", List.of(
                            Map.of("type", "pickup", "locationLabel", "Synthetic yard"),
                            Map.of("type", "delivery", "locationLabel", "Synthetic dock"))))
                    .post("/api/v1/orders").statusCode();
            case "GET /api/v1/loads" -> request.get("/api/v1/loads").statusCode();
            case "GET /api/v1/loads/{id}" -> request.get("/api/v1/loads/" + loadA).statusCode();
            case "POST /api/v1/loads/{id}/assignment" -> request.header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(ContentType.JSON)
                    .body(Map.of("driverId", driverA.toString(), "truckId", truckA.toString(),
                            "start", "2027-05-04T10:00", "end", "2027-05-04T14:00"))
                    .post("/api/v1/loads/" + loadA + "/assignment").statusCode();
            case "POST /api/v1/loads/{id}/dispatch" -> request.header("Idempotency-Key", UUID.randomUUID().toString())
                    .post("/api/v1/loads/" + loadA + "/dispatch").statusCode();
            case "POST /api/v1/loads/{id}/stops/{stopId}/events" -> request.header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(ContentType.JSON).body(Map.of("type", "arrived", "occurredAt", "2026-12-01T08:00"))
                    .post("/api/v1/loads/" + loadA + "/stops/" + stopA + "/events").statusCode();
            case "GET /api/v1/resources/availability" -> request.queryParam("start", "2027-05-04T10:00")
                    .queryParam("end", "2027-05-04T14:00").get("/api/v1/resources/availability").statusCode();
            case "POST /api/v1/loads/{id}/documents" -> request.header("Idempotency-Key", UUID.randomUUID().toString())
                    .multiPart("file", "pod.pdf", "%PDF-1.4 synthetic".getBytes(java.nio.charset.StandardCharsets.US_ASCII), "application/pdf")
                    .multiPart("documentType", "pod")
                    .post("/api/v1/loads/" + loadA + "/documents").statusCode();
            case "POST /api/v1/loads/{id}/receipts" -> request.header("Idempotency-Key", UUID.randomUUID().toString())
                    .multiPart("file", "lumper.pdf", "%PDF-1.4 synthetic".getBytes(java.nio.charset.StandardCharsets.US_ASCII), "application/pdf")
                    .multiPart("documentType", "lumper_receipt")
                    .post("/api/v1/loads/" + loadA + "/receipts").statusCode();
            case "GET /api/v1/loads/{id}/documents" -> request.get("/api/v1/loads/" + loadA + "/documents").statusCode();
            case "GET /api/v1/loads/{id}/documents/{documentId}/content" ->
                    request.get("/api/v1/loads/" + loadA + "/documents/" + documentA + "/content").statusCode();
            case "GET /api/v1/documents/pods" -> request.get("/api/v1/documents/pods").statusCode();
            case "GET /api/v1/work/action-required" -> request.get("/api/v1/work/action-required").statusCode();
            case "PUT /api/v1/loads/{id}/owner" -> request.header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 0)).put("/api/v1/loads/" + loadA + "/owner").statusCode();
            case "GET /api/v1/loads/{id}/owner" -> request.get("/api/v1/loads/" + loadA + "/owner").statusCode();
            case "POST /api/v1/work/items/{itemId}/assign" -> request.header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 0)).post("/api/v1/work/items/POD_MISSING:" + loadA + "/assign").statusCode();
            case "POST /api/v1/work/items/{itemId}/claim" -> request.header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 0)).post("/api/v1/work/items/POD_MISSING:" + loadA + "/claim").statusCode();
            case "POST /api/v1/work/items/{itemId}/release" -> request.header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 0)).post("/api/v1/work/items/POD_MISSING:" + loadA + "/release").statusCode();
            case "GET /api/v1/work/items/{itemId}/assignment" -> request.get("/api/v1/work/items/POD_MISSING:" + loadA + "/assignment").statusCode();
            case "GET /api/v1/work/items/{itemId}/eligible-assignees" -> request.get("/api/v1/work/items/POD_MISSING:" + loadA
                    + "/eligible-assignees").statusCode();
            case "GET /api/v1/work/people" -> request.get("/api/v1/work/people").statusCode();
            case "GET /api/v1/billing/readiness" -> request.get("/api/v1/billing/readiness").statusCode();
            case "GET /api/v1/customers" -> request.get("/api/v1/customers").statusCode();
            case "POST /api/v1/customers" -> request.header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("legalName", "Cross Tenant " + UUID.randomUUID())).post("/api/v1/customers").statusCode();
            case "GET /api/v1/customers/{id}" -> request.get("/api/v1/customers/" + customerA).statusCode();
            case "PUT /api/v1/customers/{id}" -> request.header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("legalName", "Taken over", "version", 0)).put("/api/v1/customers/" + customerA).statusCode();
            case "GET /api/v1/orders/{id}/customer" -> request.get("/api/v1/orders/" + orderA + "/customer").statusCode();
            case "PUT /api/v1/orders/{id}/customer" -> request.header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("customerId", customerA.toString())).put("/api/v1/orders/" + orderA + "/customer").statusCode();
            case "POST /api/v1/loads/{id}/problems" -> request.header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).post("/api/v1/loads/" + loadA + "/problems").statusCode();
            case "PUT /api/v1/loads/{id}/problems/{problemId}" -> request.header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).put("/api/v1/loads/" + loadA + "/problems/" + UUID.randomUUID()).statusCode();
            case "POST /api/v1/loads/{id}/problems/{problemId}/resolve" -> request.header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).post("/api/v1/loads/" + loadA + "/problems/" + UUID.randomUUID() + "/resolve").statusCode();
            case "POST /api/v1/loads/{id}/problems/{problemId}/cancel" -> request.header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).post("/api/v1/loads/" + loadA + "/problems/" + UUID.randomUUID() + "/cancel").statusCode();
            case "POST /api/v1/loads/{id}/problems/{problemId}/release-hold" -> request.header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).post("/api/v1/loads/" + loadA + "/problems/" + UUID.randomUUID() + "/release-hold").statusCode();
            case "GET /api/v1/loads/{id}/problems" -> request.get("/api/v1/loads/" + loadA + "/problems").statusCode();
            case "GET /api/v1/loads/{id}/problems/{problemId}" -> request.get("/api/v1/loads/" + loadA + "/problems/" + UUID.randomUUID()).statusCode();
            case "GET /api/v1/loads/{id}/charges" -> request.get("/api/v1/loads/" + loadA + "/charges").statusCode();
            case "GET /api/v1/loads/{id}/charges/{chargeId}" -> request.get("/api/v1/loads/" + loadA + "/charges/" + UUID.randomUUID()).statusCode();
            case "GET /api/v1/billing/policy" -> request.get("/api/v1/billing/policy").statusCode();
            case "PUT /api/v1/billing/policy" -> request.header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("selfApprovalEnabled", false, "expectedVersion", 0)).put("/api/v1/billing/policy").statusCode();
            case "POST /api/v1/loads/{id}/charges" -> request
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).post("/api/v1/loads/" + loadA + "/charges").statusCode();
            case "PUT /api/v1/loads/{id}/charges/{chargeId}" -> request
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).put("/api/v1/loads/" + loadA + "/charges/" + UUID.randomUUID()).statusCode();
            case "POST /api/v1/loads/{id}/charges/{chargeId}/approve" -> request
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).post("/api/v1/loads/" + loadA + "/charges/" + UUID.randomUUID() + "/approve").statusCode();
            case "POST /api/v1/loads/{id}/charges/{chargeId}/reject" -> request
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).post("/api/v1/loads/" + loadA + "/charges/" + UUID.randomUUID() + "/reject").statusCode();
            case "POST /api/v1/loads/{id}/charges/{chargeId}/void" -> request
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).post("/api/v1/loads/" + loadA + "/charges/" + UUID.randomUUID() + "/void").statusCode();
            case "POST /api/v1/loads/{id}/charges/{chargeId}/withdraw" -> request
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).post("/api/v1/loads/" + loadA + "/charges/" + UUID.randomUUID() + "/withdraw").statusCode();
            case "GET /api/v1/orders/{id}/terms" -> request.get("/api/v1/orders/" + orderA + "/terms").statusCode();
            case "POST /api/v1/orders/{id}/terms" -> request.header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("reason", "reviewed_existing_order", "expectedVersion", 0)).post("/api/v1/orders/" + orderA + "/terms").statusCode();
            default -> throw new AssertionError("No cross-tenant request written for " + endpoint);
        };
    }

    /** A's invitation is still open and A's member still active with only the dispatcher role. */
    private void assertUnchanged() throws SQLException {
        assertThat(text("SELECT status FROM fleetops.invitation WHERE id = ?", invitationA)).isEqualTo("pending");
        assertThat(text("SELECT status FROM fleetops.membership WHERE id = ?", memberA)).isEqualTo("active");
        assertThat(text("SELECT string_agg(role, ',' ORDER BY role) FROM fleetops.membership_role WHERE membership_id = ?", memberA))
                .isEqualTo("dispatcher");
        assertThat(text("SELECT count(*)::text FROM fleetops.invitation WHERE organization_id = ?", orgA)).isEqualTo("1");
        // WF-01: A still has exactly its one order, whose one load has its two stops.
        assertThat(text("SELECT count(*)::text FROM fleetops.freight_order WHERE organization_id = ?", orgA)).isEqualTo("1");
        assertThat(text("SELECT count(*)::text FROM fleetops.load_stop WHERE load_id = ?", loadA)).isEqualTo("2");
        // WF-02: A's load is still unassigned and A's driver and truck are not booked.
        assertThat(text("SELECT count(*)::text FROM fleetops.load_assignment WHERE organization_id = ?", orgA)).isEqualTo("0");
        assertThat(text("SELECT count(*)::text FROM fleetops.resource_booking WHERE organization_id = ?", orgA)).isEqualTo("0");
        // WF-03: A's load is still planned, with no stop events and no status history.
        assertThat(text("SELECT status FROM fleetops.freight_load WHERE id = ?", loadA)).isEqualTo("planned");
        assertThat(text("SELECT count(*)::text FROM fleetops.stop_event WHERE organization_id = ?", orgA)).isEqualTo("0");
        assertThat(text("SELECT count(*)::text FROM fleetops.load_transition WHERE organization_id = ?", orgA)).isEqualTo("0");
        // WF-03 slice B: A still has its one document and no blocked-upload events.
        assertThat(text("SELECT count(*)::text FROM fleetops.document WHERE organization_id = ?", orgA)).isEqualTo("1");
        // WF-04 A2: A's customer is unchanged and A's order still has no customer.
        assertThat(text("SELECT version::text || ' ' || legal_name FROM fleetops.customer WHERE organization_id = ?", orgA))
                .isEqualTo("0 Synthetic Customer A");
        assertThat(text("SELECT count(*)::text FROM fleetops.order_customer WHERE organization_id = ?", orgA)).isEqualTo("0");
        assertThat(text("SELECT count(*)::text FROM fleetops.order_commercial_terms WHERE organization_id = ?", orgA)).isEqualTo("0");
    }

    private void syntheticOrganizations() throws SQLException {
        orgA = organization();
        orgB = organization();
        UUID ownerMembershipA = member(orgA, person("auth0|a-owner-" + shortId()), "owner");
        memberA = member(orgA, person("auth0|a-member-" + shortId()), "dispatcher");
        invitationA = UUID.randomUUID();
        admin("INSERT INTO fleetops.invitation (id, organization_id, email, roles, token_hash, invited_by_membership, expires_at) "
                + "VALUES (?, ?, ?, '{dispatcher}', ?, ?, now() + interval '1 day')", invitationA, orgA,
                "a-invitee-" + shortId() + "@example.test",
                UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", ""), ownerMembershipA);
        loadA = syntheticLoad(orgA, ownerMembershipA);
        driverA = UUID.randomUUID();
        truckA = UUID.randomUUID();
        admin("INSERT INTO fleetops.driver (id, organization_id, display_name) VALUES (?, ?, 'Synthetic Driver A')", driverA, orgA);
        admin("INSERT INTO fleetops.truck (id, organization_id, unit_number) VALUES (?, ?, 'CT-101')", truckA, orgA);
        stopA = UUID.fromString(text("SELECT id::text FROM fleetops.load_stop WHERE sequence = 1 AND load_id = ?", loadA));
        // A document row for A's load (the database allows it on any status; the API checks "delivered").
        documentA = UUID.randomUUID();
        admin("INSERT INTO fleetops.document (id, organization_id, load_id, document_type, version, content_type, size_bytes, sha256, "
                + "file_name, storage_key, uploaded_by_membership) VALUES (?, ?, ?, 'pod', 1, 'application/pdf', 18, ?, 'pod.pdf', ?, ?)",
                documentA, orgA, loadA, "0".repeat(64), orgA + "/" + loadA + "/" + documentA, ownerMembershipA);
        customerA = UUID.randomUUID();
        admin("INSERT INTO fleetops.customer (id, organization_id, legal_name, created_by_membership, updated_by_membership) "
                + "VALUES (?, ?, 'Synthetic Customer A', ?, ?)", customerA, orgA, ownerMembershipA, ownerMembershipA);
        orderA = UUID.fromString(text("SELECT order_id::text FROM fleetops.freight_load WHERE id = ?", loadA));
        ownerB = "auth0|b-owner-" + shortId();
        member(orgB, person(ownerB), "owner");
        member(orgB, person("auth0|b-member-" + shortId()), "dispatcher");
    }

    /** A synthetic order with its load and two stops, made in one statement (one transaction). */
    private static UUID syntheticLoad(UUID org, UUID creatorMembership) throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement("""
                WITH o AS (INSERT INTO fleetops.freight_order (organization_id, reference, created_by_membership)
                           VALUES (?, ?, ?) RETURNING organization_id, id),
                     l AS (INSERT INTO fleetops.freight_load (organization_id, order_id)
                           SELECT organization_id, id FROM o RETURNING organization_id, id)
                INSERT INTO fleetops.load_stop (organization_id, load_id, sequence, stop_type, location_label)
                SELECT l.organization_id, l.id, s.seq, s.kind, s.label FROM l,
                       (VALUES (1, 'pickup', 'Synthetic yard'), (2, 'delivery', 'Synthetic dock')) AS s (seq, kind, label)
                RETURNING load_id""")) {
            s.setObject(1, org);
            s.setString(2, "CT-A-" + shortId());
            s.setObject(3, creatorMembership);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private static String text(String sql, Object param) throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setObject(1, param);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    private static UUID organization() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "ct-" + shortId());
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
