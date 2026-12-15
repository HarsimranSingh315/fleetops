package ca.fleetops.platform.authorization;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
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
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import ca.fleetops.platform.membership.application.InvitationDelivery;
import ca.fleetops.testsupport.FakeClamd;
import ca.fleetops.testsupport.PostgresIntegrationTest;
import ca.fleetops.testsupport.TestIssuer;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;

/**
 * SEC-07 (ID-4, #19): a test per endpoint per role. The cases are generated from the live endpoint list
 * ({@link AccessInventory}), but the expected answers are written out by hand in {@link #EXPECTED},
 * independently of {@link RolePermissions}: an accidental grant in the code can't change what the test
 * expects. An endpoint without a row here, or a row without an endpoint, fails the build. Synthetic data.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PermissionMatrixTest extends PostgresIntegrationTest {

    private static final TestIssuer ISSUER = new TestIssuer();
    private static final String HEADER = "FleetOps-Organization";

    @DynamicPropertySource
    static void identity(DynamicPropertyRegistry registry) {
        registry.add("fleetops.security.environment", () -> "test");
        registry.add("fleetops.security.issuer", () -> TestIssuer.ISSUER);
        registry.add("fleetops.security.audience", () -> TestIssuer.AUDIENCE);
        registry.add("fleetops.security.jwk-set-uri", ISSUER::jwkSetUri);
        registry.add("fleetops.invitations.userinfo-uri", ISSUER::userInfoUri);
        registry.add("fleetops.documents.root", () -> DOCUMENTS.toString());
        registry.add("fleetops.documents.clamd-port", FakeClamd::port);
    }

    /** WF-03 slice B: documents go to a temporary folder, scanned by the stand-in scanner. */
    private static final Path DOCUMENTS = temporaryFolder();

    private static Path temporaryFolder() {
        try {
            return Files.createTempDirectory("fleetops-pm-documents");
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @TestConfiguration
    static class Delivery {
        @Bean
        @Primary
        InvitationDelivery sendsNothing() {
            return invitation -> {
            };
        }
    }

    /** Who calls. Order matches the columns of {@link #EXPECTED}. */
    enum Caller { OWNER, ADMIN, MANAGER, DISPATCHER, SUPPORT, ACCOUNTING, DRIVER, OTHER_ORGANIZATION, NO_ACCOUNT, ANONYMOUS }

    /**
     * Expected HTTP status per endpoint, for: owner, admin, manager, dispatcher, support, accounting,
     * driver, owner of another organization, signed in without a FleetOps account, anonymous.
     * 404 for the other organization means "refused without revealing anything" (ID-1). For the three
     * token endpoints a malformed token is sent: 404 there means "got past access control".
     */
    static final Map<String, int[]> EXPECTED = new LinkedHashMap<>();
    static {
        EXPECTED.put("GET /api/v1/me",                         new int[] {200, 200, 200, 200, 200, 200, 200, 404, 403, 401});
        EXPECTED.put("GET /api/v1/invitations",                new int[] {200, 200, 403, 403, 403, 403, 403, 404, 403, 401});
        EXPECTED.put("POST /api/v1/invitations",               new int[] {201, 201, 403, 403, 403, 403, 403, 404, 403, 401});
        EXPECTED.put("DELETE /api/v1/invitations/{id}",        new int[] {204, 204, 403, 403, 403, 403, 403, 404, 403, 401});
        EXPECTED.put("POST /api/v1/invitations/lookup",        new int[] {404, 404, 404, 404, 404, 404, 404, 404, 403, 404});
        EXPECTED.put("POST /api/v1/invitations/login-setup",   new int[] {404, 404, 404, 404, 404, 404, 404, 404, 403, 404});
        EXPECTED.put("POST /api/v1/invitations/accept",        new int[] {404, 404, 404, 404, 404, 404, 404, 404, 404, 401});
        EXPECTED.put("GET /api/v1/memberships",                new int[] {200, 200, 403, 403, 403, 403, 403, 404, 403, 401});
        EXPECTED.put("PATCH /api/v1/memberships/{id}/roles",   new int[] {200, 200, 403, 403, 403, 403, 403, 404, 403, 401});
        EXPECTED.put("DELETE /api/v1/memberships/{id}",        new int[] {204, 204, 403, 403, 403, 403, 403, 404, 403, 401});
        // WF-01 (#81, founder 6 Dec 2026): owner, admin and dispatcher create; the office roles view; drivers neither.
        EXPECTED.put("POST /api/v1/orders",                    new int[] {201, 201, 403, 201, 403, 403, 403, 404, 403, 401});
        EXPECTED.put("GET /api/v1/loads",                      new int[] {200, 200, 200, 200, 200, 200, 403, 404, 403, 401});
        EXPECTED.put("GET /api/v1/loads/{id}",                 new int[] {200, 200, 200, 200, 200, 200, 403, 404, 403, 401});
        // WF-02 (#87, founder 6 Dec 2026): owner, admin and dispatcher assign; the office roles see who is free.
        EXPECTED.put("POST /api/v1/loads/{id}/assignment",     new int[] {201, 201, 403, 201, 403, 403, 403, 404, 403, 401});
        EXPECTED.put("GET /api/v1/resources/availability",     new int[] {200, 200, 200, 200, 200, 200, 403, 404, 403, 401});
        // WF-03 (#91): the roles that assign also dispatch and record stop events.
        EXPECTED.put("POST /api/v1/loads/{id}/dispatch",       new int[] {200, 200, 403, 200, 403, 403, 403, 404, 403, 401});
        EXPECTED.put("POST /api/v1/loads/{id}/stops/{stopId}/events", new int[] {201, 201, 403, 201, 403, 403, 403, 404, 403, 401});
        // WF-03 slice B (#91): the roles that dispatch add proof of delivery; the office roles see and download it.
        EXPECTED.put("POST /api/v1/loads/{id}/documents",      new int[] {201, 201, 403, 201, 403, 403, 403, 404, 403, 401});
        // A4.2 (#147): receipts by owner and accounting, without dispatch permissions.
        EXPECTED.put("POST /api/v1/loads/{id}/receipts",       new int[] {201, 403, 403, 403, 403, 201, 403, 404, 403, 401});
        EXPECTED.put("GET /api/v1/loads/{id}/documents",       new int[] {200, 200, 200, 200, 200, 200, 403, 404, 403, 401});
        EXPECTED.put("GET /api/v1/loads/{id}/documents/{documentId}/content", new int[] {200, 200, 200, 200, 200, 200, 403, 404, 403, 401});
        EXPECTED.put("GET /api/v1/documents/pods",             new int[] {200, 200, 200, 200, 200, 200, 403, 404, 403, 401});
        // #153: load owners and work assignments (404 = got past access control, unknown load).
        EXPECTED.put("PUT /api/v1/loads/{id}/owner", new int[] {404, 404, 404, 404, 403, 403, 403, 404, 403, 401});
        EXPECTED.put("GET /api/v1/loads/{id}/owner", new int[] {404, 404, 404, 404, 404, 404, 403, 404, 403, 401});
        EXPECTED.put("POST /api/v1/work/items/{itemId}/assign", new int[] {404, 404, 404, 403, 403, 403, 403, 404, 403, 401});
        EXPECTED.put("POST /api/v1/work/items/{itemId}/claim", new int[] {404, 404, 404, 404, 404, 404, 403, 404, 403, 401});
        EXPECTED.put("POST /api/v1/work/items/{itemId}/release", new int[] {404, 404, 404, 404, 404, 404, 403, 404, 403, 401});
        EXPECTED.put("GET /api/v1/work/items/{itemId}/assignment", new int[] {404, 404, 404, 404, 404, 404, 403, 404, 403, 401});
        // G-5: who can take an item (assigners only; an unknown item is 404) and names for the work list (office roles).
        EXPECTED.put("GET /api/v1/work/items/{itemId}/eligible-assignees", new int[] {404, 404, 404, 403, 403, 403, 403, 404, 403, 401});
        EXPECTED.put("GET /api/v1/work/people",                new int[] {200, 200, 200, 200, 200, 200, 403, 404, 403, 401});
        // G-1 (#155): the action-required list for every office role (financial details only with billing.read).
        EXPECTED.put("GET /api/v1/work/action-required",       new int[] {200, 200, 200, 200, 200, 200, 403, 404, 403, 401});
        // WF-04 A1 (#103): billing readiness, read-only, for owner, admin and accounting (founder, 12 Dec 2026).
        EXPECTED.put("GET /api/v1/billing/readiness",          new int[] {200, 200, 403, 403, 403, 200, 403, 404, 403, 401});
        // WF-04 A2 (#113): customers.view (owner, admin, manager, dispatcher, accounting), customers.manage (owner, admin,
        // accounting), orders.customer (owner, admin, dispatcher, accounting).
        EXPECTED.put("GET /api/v1/customers",                  new int[] {200, 200, 200, 200, 403, 200, 403, 404, 403, 401});
        EXPECTED.put("GET /api/v1/customers/{id}",             new int[] {200, 200, 200, 200, 403, 200, 403, 404, 403, 401});
        EXPECTED.put("POST /api/v1/customers",                 new int[] {201, 201, 403, 403, 403, 201, 403, 404, 403, 401});
        EXPECTED.put("PUT /api/v1/customers/{id}",             new int[] {200, 200, 403, 403, 403, 200, 403, 404, 403, 401});
        EXPECTED.put("GET /api/v1/orders/{id}/customer",       new int[] {200, 200, 200, 200, 403, 200, 403, 404, 403, 401});
        EXPECTED.put("PUT /api/v1/orders/{id}/customer",       new int[] {200, 200, 403, 200, 403, 200, 403, 404, 403, 401});
        // WF-04 A2.1 (#120): order terms are seen with customers.view; amended or reviewed with orders.terms (owner, accounting).
        EXPECTED.put("POST /api/v1/loads/{id}/charges", new int[] {404, 404, 403, 404, 403, 404, 403, 404, 403, 401});
        EXPECTED.put("PUT /api/v1/loads/{id}/charges/{chargeId}", new int[] {404, 404, 403, 404, 403, 404, 403, 404, 403, 401});
        EXPECTED.put("POST /api/v1/loads/{id}/charges/{chargeId}/approve", new int[] {404, 403, 403, 403, 403, 404, 403, 404, 403, 401});
        EXPECTED.put("POST /api/v1/loads/{id}/charges/{chargeId}/reject", new int[] {404, 403, 403, 403, 403, 404, 403, 404, 403, 401});
        EXPECTED.put("POST /api/v1/loads/{id}/charges/{chargeId}/void", new int[] {404, 403, 403, 403, 403, 404, 403, 404, 403, 401});
        EXPECTED.put("POST /api/v1/loads/{id}/charges/{chargeId}/withdraw", new int[] {404, 404, 403, 404, 403, 404, 403, 404, 403, 401});
        // A3a follow-up (#122, #121): reading charges (404 = got past access control, unknown load); the sole-approver
        // exception is read by approvers and set by the owner only (founder, 12 Dec 2026).
        EXPECTED.put("GET /api/v1/loads/{id}/charges", new int[] {404, 404, 403, 404, 403, 404, 403, 404, 403, 401});
        EXPECTED.put("GET /api/v1/loads/{id}/charges/{chargeId}", new int[] {404, 404, 403, 404, 403, 404, 403, 404, 403, 401});
        EXPECTED.put("GET /api/v1/billing/policy", new int[] {200, 403, 403, 403, 403, 200, 403, 404, 403, 401});
        EXPECTED.put("PUT /api/v1/billing/policy", new int[] {200, 403, 403, 403, 403, 403, 403, 404, 403, 401});
        EXPECTED.put("GET /api/v1/orders/{id}/terms",          new int[] {200, 200, 200, 200, 403, 200, 403, 404, 403, 401});
        EXPECTED.put("POST /api/v1/orders/{id}/terms",         new int[] {201, 403, 403, 403, 403, 201, 403, 404, 403, 401});
        // A4 (#142): problems and billing holds (404 = got past access control, unknown load). Releasing a hold: owner, manager.
        EXPECTED.put("POST /api/v1/loads/{id}/problems", new int[] {404, 404, 404, 404, 404, 404, 403, 404, 403, 401});
        EXPECTED.put("PUT /api/v1/loads/{id}/problems/{problemId}", new int[] {404, 404, 404, 404, 404, 404, 403, 404, 403, 401});
        EXPECTED.put("POST /api/v1/loads/{id}/problems/{problemId}/resolve", new int[] {404, 404, 404, 404, 404, 404, 403, 404, 403, 401});
        EXPECTED.put("POST /api/v1/loads/{id}/problems/{problemId}/cancel", new int[] {404, 404, 404, 404, 404, 404, 403, 404, 403, 401});
        EXPECTED.put("POST /api/v1/loads/{id}/problems/{problemId}/release-hold", new int[] {404, 403, 404, 403, 403, 403, 403, 404, 403, 401});
        EXPECTED.put("GET /api/v1/loads/{id}/problems", new int[] {404, 404, 404, 404, 404, 404, 403, 404, 403, 401});
        EXPECTED.put("GET /api/v1/loads/{id}/problems/{problemId}", new int[] {404, 404, 404, 404, 404, 404, 403, 404, 403, 401});
    }

    @Autowired
    AccessInventory inventory;

    @LocalServerPort
    int port;

    private UUID orgA;
    private UUID ownerA;
    private final Map<Caller, String> subjects = new LinkedHashMap<>();

    @Test
    void SEC07_everyEndpointHasExpectationsAndEveryExpectationAnEndpoint() {
        TreeSet<String> live = new TreeSet<>();
        inventory.endpoints().forEach(e -> live.add(e.key()));
        assertThat(live).as("endpoints without a row in EXPECTED, or rows without an endpoint")
                .isEqualTo(new TreeSet<>(EXPECTED.keySet()));
    }

    @Test
    void SEC07_theDocumentListsExactlyTheLiveEndpoints() throws Exception {
        String doc = Files.readString(Path.of("../../docs/engineering/permission-matrix.md"));
        TreeSet<String> documented = new TreeSet<>();
        Matcher m = Pattern.compile("^\\| `((?:GET|POST|PATCH|DELETE|PUT) /[^`]+)` \\|", Pattern.MULTILINE).matcher(doc);
        while (m.find()) {
            documented.add(m.group(1));
        }
        TreeSet<String> live = new TreeSet<>();
        inventory.endpoints().forEach(e -> live.add(e.key()));
        assertThat(documented).isEqualTo(live);
    }

    @TestFactory
    Stream<DynamicTest> SEC07_everyEndpointAsEveryCaller() throws SQLException {
        RestAssured.port = port;
        syntheticOrganizations();
        List<DynamicTest> tests = new ArrayList<>();
        for (AccessInventory.Endpoint endpoint : inventory.endpoints()) {
            int[] expected = EXPECTED.get(endpoint.key());
            if (expected == null) {
                continue; // reported by SEC07_everyEndpointHasExpectationsAndEveryExpectationAnEndpoint
            }
            for (Caller caller : Caller.values()) {
                int status = expected[caller.ordinal()];
                tests.add(DynamicTest.dynamicTest("SEC07 " + endpoint.key() + " as " + caller + " -> " + status,
                        () -> assertThat(call(endpoint.key(), caller))
                                .as("%s as %s", endpoint.key(), caller).isEqualTo(status)));
            }
        }
        return tests.stream();
    }

    // ---- requests, one per endpoint (independent of the production matrix) -------------------

    private int call(String endpoint, Caller caller) throws Exception {
        RequestSpecification request = as(caller);
        String inOrganization = orgA.toString();
        return switch (endpoint) {
            case "GET /api/v1/me" -> request.header(HEADER, inOrganization).get("/api/v1/me").statusCode();
            case "GET /api/v1/invitations" -> request.header(HEADER, inOrganization).get("/api/v1/invitations").statusCode();
            case "POST /api/v1/invitations" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("email", "new-" + shortId() + "@example.test", "roles", List.of("dispatcher")))
                    .post("/api/v1/invitations").statusCode();
            case "DELETE /api/v1/invitations/{id}" -> request.header(HEADER, inOrganization)
                    .delete("/api/v1/invitations/" + freshInvitation()).statusCode();
            case "POST /api/v1/invitations/lookup", "POST /api/v1/invitations/login-setup", "POST /api/v1/invitations/accept" ->
                    request.contentType(ContentType.JSON).body(Map.of("token", "not-a-token"))
                            .post(endpoint.substring("POST ".length())).statusCode();
            case "GET /api/v1/memberships" -> request.header(HEADER, inOrganization).get("/api/v1/memberships").statusCode();
            case "PATCH /api/v1/memberships/{id}/roles" -> request.header(HEADER, inOrganization).contentType(ContentType.JSON)
                    .body(Map.of("roles", List.of("support")))
                    .patch("/api/v1/memberships/" + freshMember() + "/roles").statusCode();
            case "DELETE /api/v1/memberships/{id}" -> request.header(HEADER, inOrganization)
                    .delete("/api/v1/memberships/" + freshMember()).statusCode();
            case "POST /api/v1/orders" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("reference", "PM-" + shortId(), "stops", List.of(
                            Map.of("type", "pickup", "locationLabel", "Synthetic yard"),
                            Map.of("type", "delivery", "locationLabel", "Synthetic dock"))))
                    .post("/api/v1/orders").statusCode();
            case "GET /api/v1/loads" -> request.header(HEADER, inOrganization).get("/api/v1/loads").statusCode();
            case "GET /api/v1/loads/{id}" -> request.header(HEADER, inOrganization)
                    .get("/api/v1/loads/" + freshLoad()).statusCode();
            case "POST /api/v1/loads/{id}/assignment" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("driverId", freshDriver().toString(), "truckId", freshTruck().toString(),
                            "start", "2027-05-04T10:00", "end", "2027-05-04T14:00"))
                    .post("/api/v1/loads/" + freshLoad() + "/assignment").statusCode();
            case "GET /api/v1/resources/availability" -> request.header(HEADER, inOrganization)
                    .queryParam("start", "2027-05-04T10:00").queryParam("end", "2027-05-04T14:00")
                    .get("/api/v1/resources/availability").statusCode();
            case "POST /api/v1/loads/{id}/dispatch" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .post("/api/v1/loads/" + freshAssignedLoad() + "/dispatch").statusCode();
            case "POST /api/v1/loads/{id}/stops/{stopId}/events" -> {
                UUID[] loadAndStop = freshDispatchedLoad();
                yield request.header(HEADER, inOrganization).header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(ContentType.JSON).body(Map.of("type", "arrived", "occurredAt", "2026-12-01T08:00"))
                        .post("/api/v1/loads/" + loadAndStop[0] + "/stops/" + loadAndStop[1] + "/events").statusCode();
            }
            case "POST /api/v1/loads/{id}/documents" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .multiPart("file", "pod.pdf", "%PDF-1.4 synthetic".getBytes(java.nio.charset.StandardCharsets.US_ASCII), "application/pdf")
                    .multiPart("documentType", "pod")
                    .post("/api/v1/loads/" + freshDeliveredLoad() + "/documents").statusCode();
            case "POST /api/v1/loads/{id}/receipts" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .multiPart("file", "lumper.pdf", "%PDF-1.4 synthetic".getBytes(java.nio.charset.StandardCharsets.US_ASCII), "application/pdf")
                    .multiPart("documentType", "lumper_receipt")
                    .post("/api/v1/loads/" + freshDeliveredLoad() + "/receipts").statusCode();
            case "GET /api/v1/loads/{id}/documents" -> request.header(HEADER, inOrganization)
                    .get("/api/v1/loads/" + freshDeliveredLoad() + "/documents").statusCode();
            case "GET /api/v1/loads/{id}/documents/{documentId}/content" -> {
                UUID[] loadAndDocument = freshDocument();
                yield request.header(HEADER, inOrganization)
                        .get("/api/v1/loads/" + loadAndDocument[0] + "/documents/" + loadAndDocument[1] + "/content").statusCode();
            }
            case "PUT /api/v1/loads/{id}/owner" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 0)).put("/api/v1/loads/" + UUID.randomUUID() + "/owner").statusCode();
            case "GET /api/v1/loads/{id}/owner" -> request.header(HEADER, inOrganization).get("/api/v1/loads/" + UUID.randomUUID() + "/owner").statusCode();
            case "POST /api/v1/work/items/{itemId}/assign" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 0)).post("/api/v1/work/items/POD_MISSING:" + UUID.randomUUID() + "/assign").statusCode();
            case "POST /api/v1/work/items/{itemId}/claim" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 0)).post("/api/v1/work/items/POD_MISSING:" + UUID.randomUUID() + "/claim").statusCode();
            case "POST /api/v1/work/items/{itemId}/release" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 0)).post("/api/v1/work/items/POD_MISSING:" + UUID.randomUUID() + "/release").statusCode();
            case "GET /api/v1/work/items/{itemId}/assignment" -> request.header(HEADER, inOrganization).get("/api/v1/work/items/POD_MISSING:" + UUID.randomUUID() + "/assignment").statusCode();
            case "GET /api/v1/work/items/{itemId}/eligible-assignees" -> request.header(HEADER, inOrganization)
                    .get("/api/v1/work/items/POD_MISSING:" + UUID.randomUUID() + "/eligible-assignees").statusCode();
            case "GET /api/v1/work/people" -> request.header(HEADER, inOrganization).get("/api/v1/work/people").statusCode();
            case "GET /api/v1/work/action-required" -> request.header(HEADER, inOrganization)
                    .get("/api/v1/work/action-required").statusCode();
            case "GET /api/v1/documents/pods" -> request.header(HEADER, inOrganization).get("/api/v1/documents/pods").statusCode();
            case "GET /api/v1/billing/readiness" -> request.header(HEADER, inOrganization).get("/api/v1/billing/readiness").statusCode();
            case "GET /api/v1/customers" -> request.header(HEADER, inOrganization).get("/api/v1/customers").statusCode();
            case "GET /api/v1/customers/{id}" -> request.header(HEADER, inOrganization).get("/api/v1/customers/" + freshCustomer()).statusCode();
            case "POST /api/v1/customers" -> request.header(HEADER, inOrganization).header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(ContentType.JSON).body(Map.of("legalName", "Synthetic Customer " + UUID.randomUUID()))
                    .post("/api/v1/customers").statusCode();
            case "PUT /api/v1/customers/{id}" -> request.header(HEADER, inOrganization).header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(ContentType.JSON).body(Map.of("legalName", "Synthetic Customer " + UUID.randomUUID(), "version", 0))
                    .put("/api/v1/customers/" + freshCustomer()).statusCode();
            case "GET /api/v1/orders/{id}/customer" -> request.header(HEADER, inOrganization)
                    .get("/api/v1/orders/" + orderOf(freshLoad()) + "/customer").statusCode();
            case "PUT /api/v1/orders/{id}/customer" -> request.header(HEADER, inOrganization).header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(ContentType.JSON).body(Map.of("customerId", freshCustomer().toString()))
                    .put("/api/v1/orders/" + orderOf(freshLoad()) + "/customer").statusCode();
            case "GET /api/v1/loads/{id}/charges" -> request.header(HEADER, inOrganization)
                    .get("/api/v1/loads/" + UUID.randomUUID() + "/charges").statusCode();
            case "GET /api/v1/loads/{id}/charges/{chargeId}" -> request.header(HEADER, inOrganization)
                    .get("/api/v1/loads/" + UUID.randomUUID() + "/charges/" + UUID.randomUUID()).statusCode();
            case "GET /api/v1/billing/policy" -> request.header(HEADER, inOrganization).get("/api/v1/billing/policy").statusCode();
            case "PUT /api/v1/billing/policy" -> request.header(HEADER, inOrganization).header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(ContentType.JSON).body(Map.of("selfApprovalEnabled", false, "expectedVersion", policyVersion()))
                    .put("/api/v1/billing/policy").statusCode();
            case "POST /api/v1/loads/{id}/problems" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).post("/api/v1/loads/" + UUID.randomUUID() + "/problems").statusCode();
            case "PUT /api/v1/loads/{id}/problems/{problemId}" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).put("/api/v1/loads/" + UUID.randomUUID() + "/problems/" + UUID.randomUUID()).statusCode();
            case "POST /api/v1/loads/{id}/problems/{problemId}/resolve" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).post("/api/v1/loads/" + UUID.randomUUID() + "/problems/" + UUID.randomUUID() + "/resolve").statusCode();
            case "POST /api/v1/loads/{id}/problems/{problemId}/cancel" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).post("/api/v1/loads/" + UUID.randomUUID() + "/problems/" + UUID.randomUUID() + "/cancel").statusCode();
            case "POST /api/v1/loads/{id}/problems/{problemId}/release-hold" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).post("/api/v1/loads/" + UUID.randomUUID() + "/problems/" + UUID.randomUUID() + "/release-hold").statusCode();
            case "GET /api/v1/loads/{id}/problems" -> request.header(HEADER, inOrganization)
                    .get("/api/v1/loads/" + UUID.randomUUID() + "/problems").statusCode();
            case "GET /api/v1/loads/{id}/problems/{problemId}" -> request.header(HEADER, inOrganization)
                    .get("/api/v1/loads/" + UUID.randomUUID() + "/problems/" + UUID.randomUUID()).statusCode();
            case "POST /api/v1/loads/{id}/charges" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).post("/api/v1/loads/" + UUID.randomUUID() + "/charges").statusCode();
            case "PUT /api/v1/loads/{id}/charges/{chargeId}" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).put("/api/v1/loads/" + UUID.randomUUID() + "/charges/" + UUID.randomUUID()).statusCode();
            case "POST /api/v1/loads/{id}/charges/{chargeId}/approve" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).post("/api/v1/loads/" + UUID.randomUUID() + "/charges/" + UUID.randomUUID() + "/approve").statusCode();
            case "POST /api/v1/loads/{id}/charges/{chargeId}/reject" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).post("/api/v1/loads/" + UUID.randomUUID() + "/charges/" + UUID.randomUUID() + "/reject").statusCode();
            case "POST /api/v1/loads/{id}/charges/{chargeId}/void" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).post("/api/v1/loads/" + UUID.randomUUID() + "/charges/" + UUID.randomUUID() + "/void").statusCode();
            case "POST /api/v1/loads/{id}/charges/{chargeId}/withdraw" -> request.header(HEADER, inOrganization)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                    .body(Map.of("expectedVersion", 1)).post("/api/v1/loads/" + UUID.randomUUID() + "/charges/" + UUID.randomUUID() + "/withdraw").statusCode();
            case "GET /api/v1/orders/{id}/terms" -> request.header(HEADER, inOrganization)
                    .get("/api/v1/orders/" + orderOf(freshLoad()) + "/terms").statusCode();
            case "POST /api/v1/orders/{id}/terms" -> request.header(HEADER, inOrganization).header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(ContentType.JSON).body(Map.of("reason", "reviewed_existing_order", "expectedVersion", 0))
                    .post("/api/v1/orders/" + olderOrderWithCustomer() + "/terms").statusCode();
            default -> throw new AssertionError("No request written for " + endpoint + "; add one here and a row in EXPECTED");
        };
    }

    private RequestSpecification as(Caller caller) {
        RequestSpecification request = given();
        return caller == Caller.ANONYMOUS ? request : request.auth().oauth2(ISSUER.accessToken(subjects.get(caller)));
    }

    // ---- synthetic data --------------------------------------------------------------------------

    private void syntheticOrganizations() throws SQLException {
        orgA = organization();
        Function<String, String> subject = role -> "auth0|" + role + "-" + shortId();
        for (Caller caller : List.of(Caller.OWNER, Caller.ADMIN, Caller.MANAGER, Caller.DISPATCHER, Caller.SUPPORT,
                Caller.ACCOUNTING, Caller.DRIVER)) {
            String role = caller.name().toLowerCase();
            String id = subject.apply(role);
            UUID membership = member(orgA, person(id), role);
            if (caller == Caller.OWNER) {
                ownerA = membership;
            }
            subjects.put(caller, id);
        }
        String other = subject.apply("other");
        member(organization(), person(other), "owner");
        subjects.put(Caller.OTHER_ORGANIZATION, other);
        subjects.put(Caller.NO_ACCOUNT, subject.apply("stranger"));
    }

    private UUID freshInvitation() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.invitation (id, organization_id, email, roles, token_hash, invited_by_membership, expires_at) "
                + "VALUES (?, ?, ?, '{dispatcher}', ?, ?, now() + interval '1 day')",
                id, orgA, "pending-" + shortId() + "@example.test", UUID.randomUUID().toString().replace("-", "")
                        + UUID.randomUUID().toString().replace("-", ""), ownerA);
        return id;
    }

    /** A synthetic, active customer of organization A with a unique name. */
    private UUID freshCustomer() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.customer (id, organization_id, legal_name, created_by_membership, updated_by_membership) "
                + "VALUES (?, ?, ?, ?, ?)", id, orgA, "PM Customer " + id, ownerA, ownerA);
        return id;
    }

    /** An order of organization A that got a customer before order terms existed (so it needs a review). */
    private UUID olderOrderWithCustomer() throws SQLException {
        UUID order = orderOf(freshLoad());
        admin("INSERT INTO fleetops.order_customer (organization_id, order_id, customer_id, set_by_membership) VALUES (?, ?, ?, ?)",
                orgA, order, freshCustomer(), ownerA);
        return order;
    }

    /** The current version of organization A's sole-approver policy (0 when it has never been written). */
    private int policyVersion() throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(
                "SELECT coalesce((SELECT version FROM fleetops.billing_policy WHERE organization_id = ?), 0)")) {
            s.setObject(1, orgA);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private static UUID orderOf(UUID load) throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement("SELECT order_id FROM fleetops.freight_load WHERE id = ?")) {
            s.setObject(1, load);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    /** A synthetic order with its load and two stops in organization A, made in one statement. */
    private UUID freshLoad() throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement("""
                WITH o AS (INSERT INTO fleetops.freight_order (organization_id, reference, created_by_membership)
                           VALUES (?, ?, ?) RETURNING organization_id, id),
                     l AS (INSERT INTO fleetops.freight_load (organization_id, order_id)
                           SELECT organization_id, id FROM o RETURNING organization_id, id)
                INSERT INTO fleetops.load_stop (organization_id, load_id, sequence, stop_type, location_label)
                SELECT l.organization_id, l.id, s.seq, s.kind, s.label FROM l,
                       (VALUES (1, 'pickup', 'Synthetic yard'), (2, 'delivery', 'Synthetic dock')) AS s (seq, kind, label)
                RETURNING load_id""")) {
            s.setObject(1, orgA);
            s.setString(2, "PM-LOAD-" + shortId());
            s.setObject(3, ownerA);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    /** A planned load of organization A with a reserved assignment (its own driver and truck), in one statement. */
    private UUID freshAssignedLoad() throws SQLException {
        UUID load = freshLoad();
        admin("""
                WITH a AS (
                    INSERT INTO fleetops.load_assignment (organization_id, load_id, driver_id, truck_id, window_range, created_by_membership)
                    VALUES (?, ?, ?, ?, tstzrange('2027-05-04 10:00+00', '2027-05-04 14:00+00', '[)'), ?)
                    RETURNING id, organization_id, driver_id, truck_id, window_range)
                INSERT INTO fleetops.resource_booking (organization_id, booking_type, driver_id, truck_id, assignment_id, window_range)
                SELECT organization_id, 'assignment', driver_id, NULL, id, window_range FROM a
                UNION ALL
                SELECT organization_id, 'assignment', NULL, truck_id, id, window_range FROM a""",
                orgA, load, freshDriver(), freshTruck(), ownerA);
        return load;
    }

    /** A dispatched load of organization A (no assignment needed for stop events), and its first stop. */
    private UUID[] freshDispatchedLoad() throws SQLException {
        UUID load = freshLoad();
        admin("UPDATE fleetops.freight_load SET status = 'dispatched' WHERE id = ?", load);
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(
                "SELECT id FROM fleetops.load_stop WHERE load_id = ? AND sequence = 1")) {
            s.setObject(1, load);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return new UUID[] {load, rs.getObject(1, UUID.class)};
            }
        }
    }

    /** A delivered load of organization A (the status history allows only one step at a time). */
    private UUID freshDeliveredLoad() throws SQLException {
        UUID load = freshLoad();
        for (String step : new String[] {"dispatched", "in_transit", "delivered"}) {
            admin("UPDATE fleetops.freight_load SET status = ? WHERE id = ?", step, load);
        }
        return load;
    }

    /** A delivered load of organization A with one stored POD (row and file), and the document's id. */
    private UUID[] freshDocument() throws Exception {
        UUID load = freshDeliveredLoad();
        UUID document = UUID.randomUUID();
        byte[] bytes = "%PDF-1.4 synthetic".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        String key = orgA + "/" + load + "/" + document;
        admin("INSERT INTO fleetops.document (id, organization_id, load_id, document_type, version, content_type, size_bytes, sha256, "
                + "file_name, storage_key, uploaded_by_membership) VALUES (?, ?, ?, 'pod', 1, 'application/pdf', ?, ?, 'pod.pdf', ?, ?)",
                document, orgA, load, bytes.length, "0".repeat(64), key, ownerA);
        Path file = DOCUMENTS.resolve("store").resolve(key);
        Files.createDirectories(file.getParent());
        Files.write(file, bytes);
        return new UUID[] {load, document};
    }

    /** A synthetic driver and truck of organization A, new for each call so no booking overlaps. */
    private UUID freshDriver() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.driver (id, organization_id, display_name) VALUES (?, ?, 'Synthetic Driver')", id, orgA);
        return id;
    }

    private UUID freshTruck() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.truck (id, organization_id, unit_number) VALUES (?, ?, ?)", id, orgA, "PM-" + shortId());
        return id;
    }

    private UUID freshMember() throws SQLException {
        return member(orgA, person("auth0|target-" + shortId()), "dispatcher");
    }

    private static UUID organization() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "pm-" + shortId());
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
