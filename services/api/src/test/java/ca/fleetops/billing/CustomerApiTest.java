package ca.fleetops.billing;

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

/**
 * WF-04 A2 (#113; DOC-05, CR-14, SEC-06, SEC-08): customer billing profiles and the customer paying for an order,
 * through the HTTP API with real PostgreSQL. Synthetic data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CustomerApiTest extends PostgresIntegrationTest {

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
    private String dispatcherA;
    private String accountingB;

    @BeforeEach
    void twoSyntheticCarriers() throws SQLException {
        RestAssured.port = port;
        orgA = organization();
        orgB = organization();
        accountingA = "auth0|cust-acc-" + shortId();
        dispatcherA = "auth0|cust-disp-" + shortId();
        accountingB = "auth0|cust-b-" + shortId();
        membershipA = member(orgA, person(accountingA), "accounting");
        member(orgA, person(dispatcherA), "dispatcher");
        member(orgB, person(accountingB), "accounting");
    }

    @Test
    void DOC05_aCustomerIsSavedWithOnlyItsLegalNameAndCompletedLaterWithEveryVersionKept() throws SQLException {
        JsonPath created = create(accountingA, orgA, Map.of("legalName", "  Prairie Foods Ltd  "), UUID.randomUUID())
                .then().statusCode(201).extract().jsonPath();
        String id = created.getString("customerId");
        assertThat(created.getString("legalName")).isEqualTo("Prairie Foods Ltd");
        assertThat(created.getString("customerType")).isEqualTo("other");
        assertThat(created.getList("requiredDocuments")).containsExactly("pod");
        assertThat(created.getString("status")).isEqualTo("active");
        assertThat(created.getString("billingCurrency")).isNull();
        assertThat(created.getInt("version")).isZero();

        Map<String, Object> full = new HashMap<>(Map.of("legalName", "Prairie Foods Ltd", "customerType", "shipper",
                "billingEmail", "ap@prairie-foods.example", "addressLine1", "100 Synthetic Way", "city", "Calgary", "region", "ab",
                "postalCode", "T2P 0A1", "country", "ca", "billingCurrency", "cad", "paymentTermsDays", 30));
        full.put("requiredDocuments", List.of("pod", "bol"));
        full.put("version", 0);
        JsonPath updated = update(accountingA, orgA, id, full, UUID.randomUUID()).then().statusCode(200).extract().jsonPath();
        assertThat(updated.getInt("version")).isEqualTo(1);
        assertThat(updated.getString("region")).isEqualTo("AB");
        assertThat(updated.getString("country")).isEqualTo("CA");
        assertThat(updated.getString("billingCurrency")).isEqualTo("CAD");
        assertThat(updated.getInt("paymentTermsDays")).isEqualTo(30);
        assertThat(updated.getList("requiredDocuments")).containsExactly("pod", "bol");

        // Both versions are kept, and both saves are audited (IDs only).
        assertThat(texts("SELECT version || ':' || coalesce(profile->>'billing_currency', '-') FROM fleetops.customer_revision "
                + "WHERE customer_id = ?::uuid ORDER BY version", id)).containsExactly("0:-", "1:CAD");
        assertThat(texts("SELECT action FROM fleetops.audit_event WHERE target_id = ?::uuid ORDER BY occurred_at", id))
                .containsExactly("customer.created", "customer.updated");
        // Viewers read it; the dispatcher can see but not change it.
        assertThat(get(dispatcherA, orgA, "/api/v1/customers/" + id).statusCode()).isEqualTo(200);
        full.put("version", 1);
        assertThat(update(dispatcherA, orgA, id, full, UUID.randomUUID()).statusCode()).isEqualTo(403);
    }

    @Test
    void CR14_sendingTheSameCreateTwiceWithOneKeyMakesOneCustomer() {
        UUID key = UUID.randomUUID();
        Response first = create(accountingA, orgA, Map.of("legalName", "Northline Retail"), key);
        Response retry = create(accountingA, orgA, Map.of("legalName", "Northline Retail"), key);
        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(retry.statusCode()).isEqualTo(201);
        assertThat(retry.header("Idempotent-Replay")).isEqualTo("true");
        assertThat(retry.jsonPath().getString("customerId")).isEqualTo(first.jsonPath().getString("customerId"));
        assertThat(get(accountingA, orgA, "/api/v1/customers").jsonPath().getInt("total")).isEqualTo(1);
    }

    @Test
    void SEC08_aStaleFormIsRefusedAndNothingChanges() {
        String id = create(accountingA, orgA, Map.of("legalName", "Big Sky Supply Co"), UUID.randomUUID()).then().statusCode(201)
                .extract().path("customerId");
        update(accountingA, orgA, id, Map.of("legalName", "Big Sky Supply Co", "billingCurrency", "USD", "version", 0), UUID.randomUUID())
                .then().statusCode(200);
        Response stale = update(accountingA, orgA, id, Map.of("legalName", "Big Sky Supply", "version", 0), UUID.randomUUID());
        assertThat(stale.statusCode()).isEqualTo(409);
        assertThat(stale.jsonPath().getString("code")).isEqualTo("stale-version");
        assertThat(stale.jsonPath().getInt("currentVersion")).isEqualTo(1);
        Response noVersion = update(accountingA, orgA, id, Map.of("legalName", "Big Sky Supply"), UUID.randomUUID());
        assertThat(noVersion.jsonPath().getString("code")).isEqualTo("version-required");
        JsonPath now = get(accountingA, orgA, "/api/v1/customers/" + id).jsonPath();
        assertThat(now.getString("legalName")).isEqualTo("Big Sky Supply Co");
        assertThat(now.getString("billingCurrency")).isEqualTo("USD");
    }

    @Test
    void DOC05_aPossibleDuplicateNeedsAConfirmationAndAReferenceIsUnique() {
        create(accountingA, orgA, Map.of("legalName", "Prairie Foods Ltd.", "billingEmail", "ap@prairie.example", "reference", "PF-1"),
                UUID.randomUUID()).then().statusCode(201);
        Response similar = create(accountingA, orgA, Map.of("legalName", "PRAIRIE FOODS LIMITED"), UUID.randomUUID());
        assertThat(similar.statusCode()).isEqualTo(409);
        assertThat(similar.jsonPath().getString("code")).isEqualTo("possible-duplicate");
        assertThat(similar.jsonPath().getList("matches.reason")).containsExactly("similar-name");
        Response sameEmail = create(accountingA, orgA, Map.of("legalName", "Other Name", "billingEmail", "AP@prairie.example"),
                UUID.randomUUID());
        assertThat(sameEmail.jsonPath().getList("matches.reason")).containsExactly("same-billing-email");
        assertThat(create(accountingA, orgA, Map.of("legalName", "PRAIRIE FOODS LIMITED", "confirmDuplicate", true), UUID.randomUUID())
                .statusCode()).isEqualTo(201);
        Response reference = create(accountingA, orgA, Map.of("legalName", "Somebody Else", "reference", "pf-1", "confirmDuplicate", true),
                UUID.randomUUID());
        assertThat(reference.statusCode()).isEqualTo(409);
        assertThat(reference.jsonPath().getString("code")).isEqualTo("reference-taken");
    }

    @Test
    void DOC05_invalidFieldsAreListedAndNothingIsSaved() {
        Map<String, Object> bad = new HashMap<>(Map.of("legalName", " ", "billingEmail", "not-an-email", "country", "MX",
                "billingCurrency", "EUR", "paymentTermsDays", 500, "customerType", "carrier"));
        bad.put("requiredDocuments", List.of("pod", "visa"));
        Response refused = create(accountingA, orgA, bad, UUID.randomUUID());
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.jsonPath().getString("code")).isEqualTo("invalid-customer");
        assertThat(refused.jsonPath().getList("errors.field")).contains("legalName", "billingEmail", "country", "billingCurrency",
                "paymentTermsDays", "customerType", "requiredDocuments");
        assertThat(get(accountingA, orgA, "/api/v1/customers").jsonPath().getInt("total")).isZero();
    }

    @Test
    void DOC05_customersArePagedAndSearchedInAStableOrder() {
        for (String name : List.of("Charlie Freight", "alpha Logistics", "Bravo Brokers")) {
            create(accountingA, orgA, Map.of("legalName", name), UUID.randomUUID()).then().statusCode(201);
        }
        JsonPath one = get(accountingA, orgA, "/api/v1/customers?size=2").jsonPath();
        assertThat(one.getInt("total")).isEqualTo(3);
        assertThat(one.getList("items.legalName")).containsExactly("alpha Logistics", "Bravo Brokers");
        assertThat(get(accountingA, orgA, "/api/v1/customers?size=2&page=1").jsonPath().getList("items.legalName"))
                .containsExactly("Charlie Freight");
        assertThat(get(accountingA, orgA, "/api/v1/customers?q=brok").jsonPath().getList("items.legalName")).containsExactly("Bravo Brokers");
        assertThat(get(accountingA, orgA, "/api/v1/customers?q=%25").jsonPath().getInt("total")).isZero(); // % is searched as text
        assertThat(get(accountingA, orgA, "/api/v1/customers?status=inactive").jsonPath().getInt("total")).isZero();
        assertThat(get(accountingA, orgA, "/api/v1/customers?size=0").jsonPath().getString("code")).isEqualTo("invalid-page");
    }

    @Test
    void FIN02_anExistingOrderHasNoCustomerUntilOneIsChosen() throws SQLException {
        UUID order = order("CUST-ORDER");
        JsonPath none = get(dispatcherA, orgA, "/api/v1/orders/" + order + "/customer").then().statusCode(200).extract().jsonPath();
        assertThat(none.getString("customer")).isNull();
        String first = create(accountingA, orgA, Map.of("legalName", "First Customer"), UUID.randomUUID()).then().extract().path("customerId");
        String second = create(accountingA, orgA, Map.of("legalName", "Second Customer"), UUID.randomUUID()).then().extract().path("customerId");
        assertThat(setCustomer(dispatcherA, orgA, order, first).then().statusCode(200).extract().jsonPath().getString("customer.customerId"))
                .isEqualTo(first);
        // Changing it later is an amendment (WF-04 A2.1): it needs the order's current terms version.
        assertThat(setCustomer(accountingA, orgA, order, second).jsonPath().getString("code")).isEqualTo("terms-amendment-required");
        as(accountingA, orgA).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("customerId", second, "expectedTermsVersion", 1)).put("/api/v1/orders/" + order + "/customer").then().statusCode(200);
        assertThat(get(dispatcherA, orgA, "/api/v1/orders/" + order + "/customer").jsonPath().getString("customer.legalName"))
                .isEqualTo("Second Customer");
        assertThat(texts("SELECT count(*)::text FROM fleetops.audit_event WHERE action = 'order.customer_set' AND target_id = ?::uuid",
                order.toString())).containsExactly("2");
        // An inactive customer can't be chosen; an unknown one is not found.
        update(accountingA, orgA, first, Map.of("legalName", "First Customer", "status", "inactive", "version", 0), UUID.randomUUID())
                .then().statusCode(200);
        Response inactive = setCustomer(accountingA, orgA, order, first);
        assertThat(inactive.statusCode()).isEqualTo(409);
        assertThat(inactive.jsonPath().getString("code")).isEqualTo("customer-inactive");
        assertThat(setCustomer(accountingA, orgA, order, UUID.randomUUID().toString()).jsonPath().getString("code"))
                .isEqualTo("customer-not-found");
    }

    @Test
    void SEC06_anotherCompanyCanNeitherSeeNorUseTheseCustomers() throws SQLException {
        String id = create(accountingA, orgA, Map.of("legalName", "Valley Grocers"), UUID.randomUUID()).then().extract().path("customerId");
        assertThat(get(accountingB, orgB, "/api/v1/customers/" + id).statusCode()).isEqualTo(404);
        assertThat(get(accountingB, orgB, "/api/v1/customers").jsonPath().getInt("total")).isZero();
        assertThat(update(accountingB, orgB, id, Map.of("legalName", "Taken", "version", 0), UUID.randomUUID()).statusCode()).isEqualTo(404);
        UUID orderB = orderIn(orgB, "B-ORDER");
        assertThat(setCustomer(accountingB, orgB, orderB, id).jsonPath().getString("code")).isEqualTo("customer-not-found");
    }

    // ---- helpers -----------------------------------------------------------------------------

    private static Response create(String subject, UUID organization, Map<String, ?> body, UUID key) {
        return as(subject, organization).header("Idempotency-Key", key.toString()).contentType(ContentType.JSON).body(body)
                .post("/api/v1/customers");
    }

    private static Response update(String subject, UUID organization, String id, Map<String, ?> body, UUID key) {
        return as(subject, organization).header("Idempotency-Key", key.toString()).contentType(ContentType.JSON).body(body)
                .put("/api/v1/customers/" + id);
    }

    private static Response setCustomer(String subject, UUID organization, UUID order, String customer) {
        return as(subject, organization).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("customerId", customer)).put("/api/v1/orders/" + order + "/customer");
    }

    private static Response get(String subject, UUID organization, String path) {
        return as(subject, organization).get(path);
    }

    private static io.restassured.specification.RequestSpecification as(String subject, UUID organization) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, organization.toString());
    }

    private UUID order(String reference) throws SQLException {
        return orderIn(orgA, reference);
    }

    /** A synthetic order (with its load and stops) in {@code organization}, made by an owner member there. */
    private static UUID orderIn(UUID organization, String reference) throws SQLException {
        UUID creator = member(organization, person("auth0|cust-owner-" + shortId()), "owner");
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement("""
                WITH o AS (INSERT INTO fleetops.freight_order (organization_id, reference, created_by_membership)
                           VALUES (?, ?, ?) RETURNING organization_id, id),
                     l AS (INSERT INTO fleetops.freight_load (organization_id, order_id)
                           SELECT organization_id, id FROM o RETURNING organization_id, id, order_id)
                INSERT INTO fleetops.load_stop (organization_id, load_id, sequence, stop_type, location_label)
                SELECT l.organization_id, l.id, s.seq, s.kind, 'Synthetic place' FROM l,
                       (VALUES (1, 'pickup'), (2, 'delivery')) AS s (seq, kind)
                RETURNING (SELECT order_id FROM l)""")) {
            s.setObject(1, organization);
            s.setString(2, reference);
            s.setObject(3, creator);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private static List<String> texts(String sql, String param) throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setString(1, param);
            try (ResultSet rs = s.executeQuery()) {
                java.util.ArrayList<String> out = new java.util.ArrayList<>();
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
                return out;
            }
        }
    }

    private static UUID organization() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "cust-" + shortId());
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
