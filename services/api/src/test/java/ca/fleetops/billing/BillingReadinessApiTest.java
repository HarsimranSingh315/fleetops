package ca.fleetops.billing;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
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
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;

/**
 * WF-04 A1 (#103; FIN-02, SEC-06, SEC-07): the read-only "ready to bill" queue through the HTTP API with real
 * PostgreSQL. Synthetic data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BillingReadinessApiTest extends PostgresIntegrationTest {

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
    private UUID membershipA;
    private String accountingA;
    private String accountingB;

    @BeforeEach
    void twoSyntheticCarriers() throws SQLException {
        RestAssured.port = port;
        orgA = organization();
        orgB = organization();
        accountingA = "auth0|bill-a-" + shortId();
        accountingB = "auth0|bill-b-" + shortId();
        membershipA = member(orgA, person(accountingA), "accounting");
        member(orgB, person(accountingB), "accounting");
    }

    @Test
    void FIN02_eachDeliveredLoadListsItsChecksAndNoneIsReadyWhileInformationIsUnknown() throws SQLException {
        UUID withPod = deliveredLoad("BILL-POD", "2026-12-01 10:00+00");
        UUID withoutPod = deliveredLoad("BILL-NOPOD", "2026-12-02 10:00+00");
        load("BILL-PLANNED");
        admin("INSERT INTO fleetops.document (organization_id, load_id, document_type, version, content_type, size_bytes, sha256, "
                + "file_name, storage_key, uploaded_by_membership) VALUES (?, ?, 'pod', 1, 'application/pdf', 10, ?, 'pod.pdf', ?, ?)",
                orgA, withPod, "0".repeat(64), orgA + "/" + withPod + "/" + UUID.randomUUID(), membershipA);

        JsonPath page = get(accountingA, orgA, "").then().statusCode(200).extract().jsonPath();
        assertThat(page.getInt("total")).isEqualTo(2);
        assertThat(page.getList("items.orderReference")).containsExactly("BILL-POD", "BILL-NOPOD"); // oldest delivery first
        assertThat(page.getList("items.ready")).containsExactly(false, false);
        assertThat(page.getList("items[0].checks.code")).containsExactly("DELIVERED", "POD_RECEIVED", "BILLING_CUSTOMER_MISSING",
                "CUSTOMER_REQUIREMENTS_UNKNOWN", "LINE_HAUL_MISSING", "NO_BILLING_HOLDS", "FINANCIAL_INFORMATION_INCOMPLETE");
        // Since A4 (#142) problems are known: no open problem holds billing, so that check is met.
        assertThat(page.getList("items[0].checks.state")).containsExactly("MET", "MET", "BLOCKER", "UNKNOWN", "BLOCKER", "MET", "UNKNOWN");
        assertThat(page.getString("items[0].customerId")).isNull();
        assertThat(page.getInt("items[0].podVersion")).isEqualTo(1);
        // Several blockers at once: POD missing and the unknowns.
        assertThat(page.getList("items[1].checks.code")).contains("POD_MISSING");
        assertThat(page.getList("items[1].checks.state")).containsExactly("MET", "BLOCKER", "BLOCKER", "UNKNOWN", "BLOCKER", "MET", "UNKNOWN");
        assertThat(page.getString("items[1].podVersion")).isNull();
        assertThat(page.getString("items[0].delivered")).isEqualTo("Dec 1, 04:00 (UTC-06:00)");
        assertThat(page.getLong("items[0].waitingHours")).isGreaterThan(0);
        // No amounts exist yet, so no totals (CAD and USD would be listed separately).
        assertThat(page.getList("amounts")).isEmpty();
    }

    @Test
    void FIN02_anOlderOrderWithACustomerButNoTermsNeedsAReviewAndNothingIsAssumed() throws SQLException {
        UUID load = deliveredLoad("BILL-CUST", "2026-12-01 10:00+00");
        UUID customer = UUID.randomUUID();
        admin("INSERT INTO fleetops.customer (id, organization_id, legal_name, billing_email, required_documents, created_by_membership, "
                + "updated_by_membership) VALUES (?, ?, 'Prairie Foods Ltd', 'ap@prairie.example', '{pod,bol}', ?, ?)",
                customer, orgA, membershipA, membershipA);
        // As an order from before commercial terms existed: a customer, no terms version.
        admin("INSERT INTO fleetops.order_customer (organization_id, order_id, customer_id, set_by_membership) "
                + "SELECT organization_id, order_id, ?, ? FROM fleetops.freight_load WHERE id = ?", customer, membershipA, load);
        JsonPath page = get(accountingA, orgA, "").then().statusCode(200).extract().jsonPath();
        assertThat(page.getString("items[0].customerName")).isEqualTo("Prairie Foods Ltd");
        assertThat(page.getList("items[0].checks.code")).containsExactly("DELIVERED", "POD_MISSING", "BILLING_PROFILE_INCOMPLETE",
                "ORDER_TERMS_REVIEW_REQUIRED", "LINE_HAUL_MISSING", "NO_BILLING_HOLDS", "FINANCIAL_INFORMATION_INCOMPLETE");
        assertThat(page.getList("items[0].checks[2].details")).containsExactly("addressLine1", "city", "region", "postalCode", "country");
        assertThat(page.getString("items[0].billingCurrency")).isNull();
        assertThat(page.getString("items[0].termsVersion")).isNull();

        // The review records version 1 from the profile as it is now; its gaps become the order's blockers.
        UUID order = orderOfLoad(load);
        amend(accountingA, orgA, order, "reviewed_existing_order", 0).then().statusCode(201);
        JsonPath reviewed = get(accountingA, orgA, "").then().statusCode(200).extract().jsonPath();
        assertThat(reviewed.getList("items[0].checks.code")).containsExactly("DELIVERED", "POD_MISSING", "BILLING_PROFILE_INCOMPLETE",
                "PAYMENT_TERMS_MISSING", "BILLING_CURRENCY_MISSING", "REQUIRED_DOCUMENT_MISSING", "LINE_HAUL_MISSING",
                "NO_BILLING_HOLDS", "FINANCIAL_INFORMATION_INCOMPLETE");
        assertThat(reviewed.getList("items[0].checks[5].details")).containsExactly("bol");
        assertThat(reviewed.getInt("items[0].termsVersion")).isEqualTo(1);
    }

    @Test
    void FIN02_aProfileChangeAfterDeliveryDoesNotChangeTheLoadsTerms() throws SQLException {
        UUID load = deliveredLoad("BILL-TERMS", "2026-12-11 10:00+00");
        UUID customer = UUID.randomUUID();
        admin("INSERT INTO fleetops.customer (id, organization_id, legal_name, billing_email, address_line1, city, region, postal_code, country, "
                + "billing_currency, payment_terms_days, created_by_membership, updated_by_membership) "
                + "VALUES (?, ?, 'Northline Retail', 'ap@northline.example', '1 Synthetic Way', 'Calgary', 'AB', 'T2P 0A1', 'CA', 'CAD', 30, ?, ?)",
                customer, orgA, membershipA, membershipA);
        UUID order = orderOfLoad(load);
        given().auth().oauth2(ISSUER.accessToken(accountingA)).header(HEADER, orgA.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(io.restassured.http.ContentType.JSON)
                .body(java.util.Map.of("customerId", customer.toString())).put("/api/v1/orders/" + order + "/customer").then().statusCode(200);
        // Dec 15: the customer moves to USD, net 45, POD and BOL.
        admin("UPDATE fleetops.customer SET billing_currency = 'USD', payment_terms_days = 45, required_documents = '{pod,bol}', "
                + "version = version + 1 WHERE id = ?", customer);
        JsonPath page = get(accountingA, orgA, "").then().statusCode(200).extract().jsonPath();
        assertThat(page.getString("items[0].billingCurrency")).isEqualTo("CAD");
        assertThat(page.getList("items[0].checks.code")).containsExactly("DELIVERED", "POD_MISSING", "TERMS_DIFFER_FROM_PROFILE",
                "LINE_HAUL_MISSING", "NO_BILLING_HOLDS", "FINANCIAL_INFORMATION_INCOMPLETE");
        assertThat(page.getString("items[0].checks[2].state")).isEqualTo("INFO");
        assertThat(page.getList("items[0].checks[2].details")).containsExactly("billingCurrency", "paymentTermsDays", "requiredDocuments");
        // Applied on purpose, with a reason: now the order uses the new terms, and the earlier version is kept.
        amend(accountingA, orgA, order, "customer_profile_updated", 1).then().statusCode(201);
        JsonPath after = get(accountingA, orgA, "").then().statusCode(200).extract().jsonPath();
        assertThat(after.getString("items[0].billingCurrency")).isEqualTo("USD");
        assertThat(after.getInt("items[0].termsVersion")).isEqualTo(2);
        // A4.2 (#147): the BOL the new terms require is checked against stored documents: none yet, so it is missing.
        assertThat(after.getList("items[0].checks.code")).containsExactly("DELIVERED", "POD_MISSING", "REQUIRED_DOCUMENT_MISSING",
                "LINE_HAUL_MISSING", "NO_BILLING_HOLDS", "FINANCIAL_INFORMATION_INCOMPLETE");
        assertThat(after.getBoolean("items[0].ready")).isFalse();
    }

    @Test
    void FIN02_theQueueIsPagedInAStableOrderAndChecksItsPageSettings() throws SQLException {
        UUID first = deliveredLoad("BILL-1", "2026-12-01 10:00+00");
        UUID second = deliveredLoad("BILL-2", "2026-12-01 10:00+00"); // same time: ordered by load ID
        deliveredLoad("BILL-3", "2026-12-03 10:00+00");
        String sameTimeFirst = first.toString().compareTo(second.toString()) < 0 ? "BILL-1" : "BILL-2";
        JsonPath one = get(accountingA, orgA, "?page=0&size=2").then().statusCode(200).extract().jsonPath();
        JsonPath two = get(accountingA, orgA, "?page=1&size=2").then().statusCode(200).extract().jsonPath();
        assertThat(one.getInt("total")).isEqualTo(3);
        assertThat(one.getList("items")).hasSize(2);
        assertThat(one.getString("items[0].orderReference")).isEqualTo(sameTimeFirst);
        assertThat(two.getList("items.orderReference")).containsExactly("BILL-3");
        assertThat(get(accountingA, orgA, "?page=5&size=2").then().statusCode(200).extract().jsonPath().getList("items")).isEmpty();
        for (String bad : List.of("?size=0", "?size=201", "?page=-1", "?page=x")) {
            Response refused = get(accountingA, orgA, bad);
            assertThat(refused.statusCode()).as(bad).isEqualTo(400);
            assertThat(refused.jsonPath().getString("code")).as(bad).isEqualTo("invalid-page");
        }
    }

    @Test
    void FIN02_anOrganizationWithoutDeliveredLoadsGetsAnEmptyQueue() {
        JsonPath empty = get(accountingA, orgA, "").then().statusCode(200).extract().jsonPath();
        assertThat(empty.getInt("total")).isZero();
        assertThat(empty.getList("items")).isEmpty();
    }

    @Test
    void SEC06_anotherCompanySeesNoneOfTheseLoads() throws SQLException {
        deliveredLoad("BILL-A", "2026-12-01 10:00+00");
        JsonPath other = get(accountingB, orgB, "").then().statusCode(200).extract().jsonPath();
        assertThat(other.getInt("total")).isZero();
        assertThat(get(accountingB, orgA, "").statusCode()).isEqualTo(404);
    }

    @Test
    void SEC07_onlyOwnerAdminAndAccountingSeeTheQueue() throws SQLException {
        for (String role : List.of("owner", "admin", "accounting", "manager", "dispatcher", "support", "driver")) {
            String subject = "auth0|bill-" + role + "-" + shortId();
            member(orgA, person(subject), role);
            int expected = List.of("owner", "admin", "accounting").contains(role) ? 200 : 403;
            assertThat(get(subject, orgA, "").statusCode()).as(role).isEqualTo(expected);
        }
    }

    // ---- helpers -----------------------------------------------------------------------------

    private static Response amend(String subject, UUID organization, UUID order, String reason, int expectedVersion) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, organization.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(io.restassured.http.ContentType.JSON)
                .body(java.util.Map.of("reason", reason, "expectedVersion", expectedVersion)).post("/api/v1/orders/" + order + "/terms");
    }

    private static UUID orderOfLoad(UUID load) throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement("SELECT order_id FROM fleetops.freight_load WHERE id = ?")) {
            s.setObject(1, load);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private static Response get(String subject, UUID organization, String query) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, organization.toString())
                .get("/api/v1/billing/readiness" + query);
    }

    /** A delivered synthetic load of A whose delivery departure happened at {@code departedAt}. */
    private UUID deliveredLoad(String reference, String departedAt) throws SQLException {
        UUID load = load(reference);
        for (String step : new String[] {"dispatched", "in_transit", "delivered"}) {
            admin("UPDATE fleetops.freight_load SET status = ? WHERE id = ?", step, load);
        }
        admin("""
                INSERT INTO fleetops.stop_event (organization_id, load_id, stop_id, event_type, occurred_at, recorded_by_membership)
                SELECT organization_id, load_id, id, 'departed', ?::timestamptz, ? FROM fleetops.load_stop WHERE load_id = ? AND sequence = 2""",
                departedAt, membershipA, load);
        return load;
    }

    private UUID load(String reference) throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement("""
                WITH o AS (INSERT INTO fleetops.freight_order (organization_id, reference, created_by_membership)
                           VALUES (?, ?, ?) RETURNING organization_id, id),
                     l AS (INSERT INTO fleetops.freight_load (organization_id, order_id)
                           SELECT organization_id, id FROM o RETURNING organization_id, id)
                INSERT INTO fleetops.load_stop (organization_id, load_id, sequence, stop_type, location_label)
                SELECT l.organization_id, l.id, s.seq, s.kind, 'Synthetic place' FROM l,
                       (VALUES (1, 'pickup'), (2, 'delivery')) AS s (seq, kind)
                RETURNING load_id""")) {
            s.setObject(1, orgA);
            s.setString(2, reference);
            s.setObject(3, membershipA);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private static UUID organization() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "bill-" + shortId());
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
