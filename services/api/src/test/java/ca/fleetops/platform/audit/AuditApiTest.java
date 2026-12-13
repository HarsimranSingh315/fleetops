package ca.fleetops.platform.audit;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import ca.fleetops.platform.authorization.AccessInventory;
import ca.fleetops.platform.membership.application.InvitationDelivery;
import ca.fleetops.platform.membership.application.LoginSetup;
import ca.fleetops.platform.tenancy.application.RequestId;
import ca.fleetops.testsupport.FakeClamd;
import ca.fleetops.testsupport.PostgresIntegrationTest;
import ca.fleetops.testsupport.TestIssuer;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;

/**
 * FND-16 (#20), SEC-08 through the HTTP API. Every write endpoint is listed in {@link #CATALOGUE} with the
 * audit event it must leave (written by hand); a new write endpoint that isn't listed fails the build.
 * Each listed event is then produced through the API and checked in the log, and refused writes are
 * checked to be recorded from trusted context only. Synthetic data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AuditApiTest extends PostgresIntegrationTest {

    private static final TestIssuer ISSUER = new TestIssuer();
    private static final String HEADER = "FleetOps-Organization";
    private static final Set<String> WRITES = Set.of("POST", "PUT", "PATCH", "DELETE");

    /** Write endpoint → audit event it leaves when it succeeds, or "none: <why>". */
    static final Map<String, String> CATALOGUE = new LinkedHashMap<>();
    static {
        CATALOGUE.put("POST /api/v1/invitations", "invitation.created");
        CATALOGUE.put("DELETE /api/v1/invitations/{id}", "invitation.revoked");
        CATALOGUE.put("POST /api/v1/invitations/accept", "invitation.accepted");
        CATALOGUE.put("POST /api/v1/invitations/lookup", "none: reads an open invitation, changes nothing");
        CATALOGUE.put("POST /api/v1/invitations/login-setup", "none: asks Auth0 for a link, changes nothing in FleetOps");
        CATALOGUE.put("PATCH /api/v1/memberships/{id}/roles", "membership.roles_changed");
        CATALOGUE.put("DELETE /api/v1/memberships/{id}", "membership.removed or membership.left");
        CATALOGUE.put("POST /api/v1/orders", "order.created");
        CATALOGUE.put("POST /api/v1/loads/{id}/assignment", "assignment.created");
        CATALOGUE.put("POST /api/v1/loads/{id}/dispatch", "load.status_changed");
        CATALOGUE.put("POST /api/v1/loads/{id}/stops/{stopId}/events", "stop_event.recorded");
        CATALOGUE.put("POST /api/v1/loads/{id}/documents", "document.uploaded, or document.blocked when the virus scan finds something");
        CATALOGUE.put("POST /api/v1/loads/{id}/receipts", "document.uploaded, or document.blocked when the virus scan finds something");
        CATALOGUE.put("PUT /api/v1/loads/{id}/owner", "work.load_owner_changed");
        CATALOGUE.put("POST /api/v1/work/items/{itemId}/assign", "work.assignment_changed");
        CATALOGUE.put("POST /api/v1/work/items/{itemId}/claim", "work.assignment_changed");
        CATALOGUE.put("POST /api/v1/work/items/{itemId}/release", "work.assignment_changed");
        CATALOGUE.put("POST /api/v1/customers", "customer.created");
        CATALOGUE.put("PUT /api/v1/customers/{id}", "customer.updated");
        CATALOGUE.put("PUT /api/v1/orders/{id}/customer", "order.customer_set, and order.terms_set when terms are captured or amended");
        CATALOGUE.put("POST /api/v1/loads/{id}/charges", "charge.changed");
        CATALOGUE.put("PUT /api/v1/loads/{id}/charges/{chargeId}", "charge.changed");
        CATALOGUE.put("POST /api/v1/loads/{id}/charges/{chargeId}/approve", "charge.changed");
        CATALOGUE.put("POST /api/v1/loads/{id}/charges/{chargeId}/reject", "charge.changed");
        CATALOGUE.put("POST /api/v1/loads/{id}/charges/{chargeId}/void", "charge.changed");
        CATALOGUE.put("POST /api/v1/loads/{id}/charges/{chargeId}/withdraw", "charge.changed");
        CATALOGUE.put("POST /api/v1/loads/{id}/problems", "problem.changed");
        CATALOGUE.put("PUT /api/v1/loads/{id}/problems/{problemId}", "problem.changed");
        CATALOGUE.put("POST /api/v1/loads/{id}/problems/{problemId}/resolve", "problem.changed");
        CATALOGUE.put("POST /api/v1/loads/{id}/problems/{problemId}/cancel", "problem.changed");
        CATALOGUE.put("POST /api/v1/loads/{id}/problems/{problemId}/release-hold", "problem.changed");
        CATALOGUE.put("PUT /api/v1/billing/policy", "billing.self_approval_enabled or billing.self_approval_disabled");
        CATALOGUE.put("POST /api/v1/orders/{id}/terms", "order.terms_set");
    }

    @DynamicPropertySource
    static void identity(DynamicPropertyRegistry registry) {
        registry.add("fleetops.security.environment", () -> "test");
        registry.add("fleetops.security.issuer", () -> TestIssuer.ISSUER);
        registry.add("fleetops.security.audience", () -> TestIssuer.AUDIENCE);
        registry.add("fleetops.security.jwk-set-uri", ISSUER::jwkSetUri);
        registry.add("fleetops.invitations.userinfo-uri", ISSUER::userInfoUri);
        registry.add("fleetops.documents.root", () -> System.getProperty("java.io.tmpdir") + "/fleetops-audit-documents");
        registry.add("fleetops.documents.clamd-port", FakeClamd::port);
    }

    /** Keeps the token the email would carry; links for login setup are fake. */
    static final Map<String, String> TOKENS = new ConcurrentHashMap<>();

    @TestConfiguration
    static class Delivery {
        @Bean
        @Primary
        InvitationDelivery outbox() {
            return invitation -> TOKENS.put(invitation.email().toLowerCase(), invitation.token());
        }

        @Bean
        @Primary
        LoginSetup logins() {
            return email -> Optional.of("https://login.example.test/set-password?one-time");
        }
    }

    @Autowired
    AccessInventory inventory;

    @LocalServerPort
    int port;

    private UUID org;
    private String owner;
    private UUID ownerUser;
    private String dispatcher;
    private UUID dispatcherUser;
    private UUID dispatcherMembership;

    @BeforeEach
    void syntheticData() throws SQLException {
        RestAssured.port = port;
        org = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", org, "aa-" + shortId());
        owner = "auth0|owner-" + shortId();
        ownerUser = person(owner);
        member(org, ownerUser, "owner");
        dispatcher = "auth0|dispatcher-" + shortId();
        dispatcherUser = person(dispatcher);
        dispatcherMembership = member(org, dispatcherUser, "dispatcher");
    }

    @Test
    void SEC08_everyWriteEndpointIsInTheAuditCatalogue() {
        TreeSet<String> live = new TreeSet<>();
        inventory.endpoints().stream().filter(e -> WRITES.contains(e.method())).forEach(e -> live.add(e.key()));
        assertThat(live).as("write endpoints missing from CATALOGUE, or catalogue rows without an endpoint")
                .isEqualTo(new TreeSet<>(CATALOGUE.keySet()));
    }

    @Test
    void SEC08_everyListedWriteLeavesItsEvent() throws SQLException {
        // Invitation created, then revoked.
        String email = "audit-" + shortId() + "@example.test";
        Response created = as(owner).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("email", email, "roles", List.of("dispatcher"))).post("/api/v1/invitations");
        created.then().statusCode(201);
        UUID invitation = UUID.fromString(created.path("id"));
        as(owner).delete("/api/v1/invitations/" + invitation).then().statusCode(204);

        // A new invitation, accepted by a new person.
        as(owner).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("email", email, "roles", List.of("support")))
                .post("/api/v1/invitations").then().statusCode(201);
        String joiner = "auth0|joiner-" + shortId();
        ISSUER.setUserInfo(joiner, email, true);
        given().auth().oauth2(ISSUER.accessToken(joiner)).contentType(ContentType.JSON)
                .body(Map.of("token", TOKENS.get(email))).post("/api/v1/invitations/accept").then().statusCode(200);
        UUID joinerUser = UUID.fromString(text("SELECT user_id::text FROM fleetops.external_identity WHERE subject = ?", joiner));

        // Lookup and login setup change nothing and leave nothing.
        long before = count();
        given().contentType(ContentType.JSON).body(Map.of("token", "A".repeat(43))).post("/api/v1/invitations/lookup");
        given().contentType(ContentType.JSON).body(Map.of("token", "A".repeat(43))).post("/api/v1/invitations/login-setup");
        assertThat(count()).isEqualTo(before);

        // Roles changed: one event with from and to, tied to the request by its ID.
        Response changed = as(owner).contentType(ContentType.JSON).body(Map.of("roles", List.of("manager")))
                .patch("/api/v1/memberships/" + dispatcherMembership + "/roles");
        changed.then().statusCode(200);
        String requestId = changed.header(RequestId.HEADER);
        assertThat(requestId).isNotBlank();

        // Removed by the owner; the joiner leaves on their own.
        UUID joinerMembership = UUID.fromString(text(
                "SELECT id::text FROM fleetops.membership WHERE user_id = ? AND organization_id = ?", joinerUser, org));
        as(owner).delete("/api/v1/memberships/" + dispatcherMembership).then().statusCode(204);
        given().auth().oauth2(ISSUER.accessToken(joiner)).header(HEADER, org.toString())
                .delete("/api/v1/memberships/" + joinerMembership).then().statusCode(204);

        // WF-01: an order with its load and stops; the event holds IDs only (no reference, no places).
        String loadId = as(owner).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("reference", "AUDIT-" + shortId(), "stops", List.of(
                        Map.of("type", "pickup", "locationLabel", "Synthetic yard"),
                        Map.of("type", "delivery", "locationLabel", "Synthetic dock"))))
                .post("/api/v1/orders").then().statusCode(201).extract().path("loadId");

        // WF-02: a driver and truck assigned; IDs only again (no names, no unit numbers).
        UUID driver = UUID.randomUUID();
        UUID truck = UUID.randomUUID();
        admin("INSERT INTO fleetops.driver (id, organization_id, display_name) VALUES (?, ?, 'Synthetic Audit Driver')", driver, org);
        admin("INSERT INTO fleetops.truck (id, organization_id, unit_number) VALUES (?, ?, 'AUD-1')", truck, org);
        as(owner).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("driverId", driver.toString(), "truckId", truck.toString(),
                        "start", "2027-05-04T10:00", "end", "2027-05-04T14:00"))
                .post("/api/v1/loads/" + loadId + "/assignment").then().statusCode(201);

        // WF-03: dispatch, then an arrival at the first stop; IDs only again.
        String firstStop = as(owner).header("Idempotency-Key", UUID.randomUUID().toString())
                .post("/api/v1/loads/" + loadId + "/dispatch").then().statusCode(200).extract().path("stops[0].stopId");
        as(owner).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("type", "arrived", "occurredAt", "2026-12-01T08:00"))
                .post("/api/v1/loads/" + loadId + "/stops/" + firstStop + "/events").then().statusCode(201);

        assertThat(events()).containsExactly(
                "invitation.created " + ownerUser + " invitation {\"roles\": [\"dispatcher\"]}",
                "invitation.revoked " + ownerUser + " invitation {}",
                "invitation.created " + ownerUser + " invitation {\"roles\": [\"support\"]}",
                "invitation.accepted " + joinerUser + " invitation {\"roles\": [\"support\"]}",
                "membership.roles_changed " + ownerUser + " membership {\"to_roles\": [\"manager\"], \"from_roles\": [\"dispatcher\"]}",
                "membership.removed " + ownerUser + " membership {}",
                "membership.left " + joinerUser + " membership {}",
                "order.created " + ownerUser + " freight_order {}",
                "assignment.created " + ownerUser + " load_assignment {}",
                "load.status_changed " + ownerUser + " freight_load {}",
                "stop_event.recorded " + ownerUser + " stop_event {}");
        assertThat(text("SELECT request_id::text FROM fleetops.audit_event WHERE organization_id = ? AND action = 'membership.roles_changed'", org))
                .isEqualTo(requestId);

        // WF-03 slice B: a POD for the delivered load, then a file the scan blocks; IDs only (no file name, no checksum).
        for (String step : new String[] {"in_transit", "delivered"}) {
            admin("UPDATE fleetops.freight_load SET status = ? WHERE id = ?::uuid", step, loadId);
        }
        as(owner).header("Idempotency-Key", UUID.randomUUID().toString())
                .multiPart("file", "AUDIT-pod.pdf", "%PDF-1.4 synthetic".getBytes(StandardCharsets.US_ASCII), "application/pdf")
                .multiPart("documentType", "pod").post("/api/v1/loads/" + loadId + "/documents").then().statusCode(201);
        as(owner).header("Idempotency-Key", UUID.randomUUID().toString())
                .multiPart("file", "AUDIT-flagged.pdf", ("%PDF-1.4 " + FakeClamd.TEST_SIGNATURE).getBytes(StandardCharsets.US_ASCII),
                        "application/pdf")
                .multiPart("documentType", "pod").post("/api/v1/loads/" + loadId + "/documents").then().statusCode(422);
        assertThat(strings("""
                SELECT action || ' ' || actor_user_id || ' ' || target_type || ' ' || details::text
                FROM fleetops.audit_event WHERE organization_id = ? AND action LIKE 'document.%' ORDER BY occurred_at""", org))
                .containsExactly("document.uploaded " + ownerUser + " document {}", "document.blocked " + ownerUser + " freight_load {}");
        String everything = String.join(" ", strings("SELECT details::text FROM fleetops.audit_event WHERE organization_id = ?", org));
        assertThat(everything).doesNotContain("pod.pdf").doesNotContain("flagged");
        assertThat(everything).doesNotContain("@").doesNotContain(TOKENS.get(email)).doesNotContain("AUDIT-")
                .doesNotContain("Synthetic yard").doesNotContain("Synthetic Audit Driver");
    }

    @Test
    void SEC08_refusedWritesAreRecordedFromTrustedContextOnly() throws SQLException {
        String ownerB = "auth0|owner-b-" + shortId();
        UUID ownerBUser = person(ownerB);
        UUID orgB = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Other Carrier')", orgB, "ab-" + shortId());
        UUID ownerMembership = UUID.fromString(text("SELECT id::text FROM fleetops.membership WHERE user_id = ?", ownerUser));
        member(orgB, ownerBUser, "owner");

        // A member without the permission: the organization is verified, so it is kept.
        as(dispatcher).contentType(ContentType.JSON).body(Map.of("roles", List.of("dispatcher")))
                .patch("/api/v1/memberships/" + ownerMembership + "/roles")
                .then().statusCode(403).body("code", equalTo("not-allowed"));
        // Another organization's owner naming this organization: not a member, so no organization.
        given().auth().oauth2(ISSUER.accessToken(ownerB)).header(HEADER, org.toString()).contentType(ContentType.JSON)
                .body(Map.of("email", "x-" + shortId() + "@example.test", "roles", List.of("dispatcher")))
                .post("/api/v1/invitations").then().statusCode(404);
        // A made-up organization header: nothing to verify.
        given().auth().oauth2(ISSUER.accessToken(ownerB)).header(HEADER, "not-an-organization")
                .delete("/api/v1/memberships/" + ownerMembership).then().statusCode(404);
        // Refused reads are not recorded.
        as(dispatcher).get("/api/v1/memberships").then().statusCode(403);

        assertThat(refusals(dispatcherUser)).containsExactly(org + " PATCH /api/v1/memberships/{id}/roles not-allowed");
        assertThat(refusals(ownerBUser)).containsExactly(
                "none POST /api/v1/invitations not-found",
                "none DELETE /api/v1/memberships/{id} not-found");
        String everything = String.join(" ", strings(
                "SELECT details::text FROM fleetops.audit_event WHERE action = 'request.refused' AND actor_user_id IN (?, ?)",
                dispatcherUser, ownerBUser));
        assertThat(everything).doesNotContain(ownerMembership.toString()).doesNotContain("not-an-organization");
    }

    @Test
    void SEC08_aWriteRefusedInASuspendedOrganizationIsRecorded() throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(
                "SELECT fleetops.set_organization_status(?, 'suspended', 'synthetic test')")) {
            c.createStatement().execute("SET ROLE fleetops_operator");
            s.setObject(1, org);
            s.executeQuery().close();
        }
        as(owner).delete("/api/v1/memberships/" + dispatcherMembership)
                .then().statusCode(403).body("code", equalTo("organization-suspended"));
        assertThat(refusals(ownerUser)).containsExactly(org + " DELETE /api/v1/memberships/{id} organization-suspended");
        assertThat(strings("SELECT action FROM fleetops.audit_event WHERE organization_id = ? ORDER BY occurred_at", org))
                .containsExactly("organization.status_changed", "request.refused");
    }

    // ---- helpers ------------------------------------------------------------------------------

    private RequestSpecification as(String subject) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, org.toString());
    }

    /** This organization's events: action, actor, target type, details. */
    private List<String> events() throws SQLException {
        return strings("""
                SELECT action || ' ' || actor_user_id || ' ' || target_type || ' ' || details::text
                FROM fleetops.audit_event WHERE organization_id = ? AND outcome = 'succeeded' ORDER BY occurred_at""", org);
    }

    private static List<String> refusals(UUID actor) throws SQLException {
        return strings("""
                SELECT coalesce(organization_id::text, 'none') || ' ' || (details ->> 'endpoint') || ' ' || (details ->> 'code')
                FROM fleetops.audit_event WHERE actor_user_id = ? AND action = 'request.refused' ORDER BY occurred_at""", actor);
    }

    private static long count() throws SQLException {
        return Long.parseLong(text("SELECT count(*)::text FROM fleetops.audit_event"));
    }

    private static String text(String sql, Object... params) throws SQLException {
        List<String> found = strings(sql, params);
        return found.isEmpty() ? null : found.get(0);
    }

    private static List<String> strings(String sql, Object... params) throws SQLException {
        List<String> found = new ArrayList<>();
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                s.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    found.add(rs.getString(1));
                }
            }
        }
        return found;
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
