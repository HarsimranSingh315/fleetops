package ca.fleetops.billing;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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
 * WF-04 A2.1 (#120, ADR-0024, CR-32; FIN-02, FIN-05, CR-14, SEC-06, SEC-08): commercial terms fixed per order, in
 * insert-only versions, through the HTTP API with real PostgreSQL. Synthetic data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OrderTermsApiTest extends PostgresIntegrationTest {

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
    private UUID ownerMembershipA;
    private String accountingA;
    private String dispatcherA;
    private String adminA;
    private String accountingB;

    @BeforeEach
    void twoSyntheticCarriers() throws SQLException {
        RestAssured.port = port;
        orgA = organization();
        orgB = organization();
        accountingA = "auth0|terms-acc-" + shortId();
        dispatcherA = "auth0|terms-disp-" + shortId();
        adminA = "auth0|terms-admin-" + shortId();
        accountingB = "auth0|terms-b-" + shortId();
        ownerMembershipA = member(orgA, person("auth0|terms-owner-" + shortId()), "owner");
        member(orgA, person(accountingA), "accounting");
        member(orgA, person(dispatcherA), "dispatcher");
        member(orgA, person(adminA), "admin");
        member(orgB, person(accountingB), "accounting");
    }

    @Test
    void FIN02_versionOneIsCapturedWhenTheCustomerIsFirstSetAndAProfileChangeIsNeverAppliedByItself() throws SQLException {
        UUID customer = customer(orgA, "Prairie Foods Ltd", "CAD", 30, "{pod}");
        UUID order = order(orgA, "TERMS-1");
        assertThat(get(dispatcherA, orgA, order).jsonPath().getString("current")).isNull();
        setCustomer(dispatcherA, orgA, order, customer, null).then().statusCode(200);

        JsonPath terms = get(dispatcherA, orgA, order).then().statusCode(200).extract().jsonPath();
        assertThat(terms.getInt("current.version")).isEqualTo(1);
        assertThat(terms.getString("current.reason")).isEqualTo("initial_capture");
        assertThat(terms.getString("current.billingCurrency")).isEqualTo("CAD");
        assertThat(terms.getInt("current.paymentTermsDays")).isEqualTo(30);
        assertThat(terms.getInt("current.customerProfileVersion")).isZero();
        assertThat(terms.getBoolean("reviewRequired")).isFalse();
        assertThat(terms.getList("profileDifferences")).isEmpty();

        // The profile changes: the order keeps its terms, and the exact differences are listed.
        admin("UPDATE fleetops.customer SET billing_currency = 'USD', payment_terms_days = 45, required_documents = '{pod,bol}', "
                + "version = version + 1 WHERE id = ?", customer);
        JsonPath after = get(dispatcherA, orgA, order).jsonPath();
        assertThat(after.getString("current.billingCurrency")).isEqualTo("CAD");
        assertThat(after.getInt("currentCustomerProfileVersion")).isEqualTo(1);
        assertThat(after.getList("profileDifferences.field")).containsExactly("billingCurrency", "paymentTermsDays", "requiredDocuments");
        assertThat(after.getList("profileDifferences.orderTerms")).containsExactly("CAD", 30, List.of("pod"));
        assertThat(after.getList("profileDifferences.customerProfile")).containsExactly("USD", 45, List.of("pod", "bol"));
        // Choosing the same customer again changes nothing.
        setCustomer(dispatcherA, orgA, order, customer, null).then().statusCode(200);
        assertThat(texts("SELECT version || ':' || billing_currency || ':' || reason_code FROM fleetops.order_commercial_terms "
                + "WHERE order_id = ?::uuid ORDER BY version", order.toString())).containsExactly("1:CAD:initial_capture");
        assertThat(texts("SELECT details->>'code' FROM fleetops.audit_event WHERE action = 'order.terms_set' AND target_id = ?::uuid",
                order.toString())).containsExactly("initial_capture");
    }

    @Test
    void FIN02_amendingTermsNeedsAReasonAndKeepsTheEarlierVersion() throws SQLException {
        UUID customer = customer(orgA, "Northline Retail", "CAD", 30, "{pod}");
        UUID order = order(orgA, "TERMS-2");
        setCustomer(dispatcherA, orgA, order, customer, null).then().statusCode(200);
        // Nothing differs yet: there is nothing to amend.
        assertThat(amend(accountingA, orgA, order, "customer_profile_updated", null, 1).jsonPath().getString("code")).isEqualTo("terms-unchanged");
        admin("UPDATE fleetops.customer SET payment_terms_days = 45, version = version + 1 WHERE id = ?", customer);

        assertThat(amend(accountingA, orgA, order, "because", null, 1).jsonPath().getString("code")).isEqualTo("invalid-reason");
        assertThat(amend(accountingA, orgA, order, "other", null, 1).jsonPath().getString("code")).isEqualTo("invalid-reason");
        assertThat(amend(accountingA, orgA, order, "reviewed_existing_order", null, 1).jsonPath().getString("code")).isEqualTo("invalid-reason");
        assertThat(amend(dispatcherA, orgA, order, "customer_profile_updated", null, 1).statusCode()).isEqualTo(403);
        assertThat(amend(adminA, orgA, order, "customer_profile_updated", null, 1).statusCode()).isEqualTo(403);
        Response noVersion = as(accountingA, orgA).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("reason", "entry_error")).post("/api/v1/orders/" + order + "/terms");
        assertThat(noVersion.jsonPath().getString("code")).isEqualTo("version-required");

        JsonPath amended = amend(accountingA, orgA, order, "other", "Agreed by phone with the customer", 1)
                .then().statusCode(201).extract().jsonPath();
        assertThat(amended.getInt("current.version")).isEqualTo(2);
        assertThat(amended.getInt("current.paymentTermsDays")).isEqualTo(45);
        assertThat(amended.getString("current.explanation")).isEqualTo("Agreed by phone with the customer");
        assertThat(amended.getList("versions.version")).containsExactly(1, 2);
        assertThat(amended.getList("versions.paymentTermsDays")).containsExactly(30, 45);
        assertThat(amended.getList("profileDifferences")).isEmpty();
        // The audit holds the reason code only, never the explanation.
        assertThat(texts("SELECT details::text FROM fleetops.audit_event WHERE action = 'order.terms_set' AND target_id = ?::uuid "
                + "ORDER BY occurred_at", order.toString())).containsExactly("{\"code\": \"initial_capture\"}", "{\"code\": \"other\"}");
    }

    @Test
    void FIN02_changingTheBillingCustomerIsAnAuditedAmendment() throws SQLException {
        UUID first = customer(orgA, "First Customer", "CAD", 30, "{pod}");
        UUID second = customer(orgA, "Second Customer", "USD", 15, "{pod,bol}");
        UUID order = order(orgA, "TERMS-3");
        setCustomer(dispatcherA, orgA, order, first, null).then().statusCode(200);
        assertThat(setCustomer(dispatcherA, orgA, order, second, 1).statusCode()).isEqualTo(403);
        assertThat(setCustomer(accountingA, orgA, order, second, null).jsonPath().getString("code")).isEqualTo("terms-amendment-required");
        Response stale = setCustomer(accountingA, orgA, order, second, 0);
        assertThat(stale.jsonPath().getString("code")).isEqualTo("stale-version");
        assertThat(stale.jsonPath().getInt("currentVersion")).isEqualTo(1);
        assertThat(customerOf(order)).isEqualTo(first);

        setCustomer(accountingA, orgA, order, second, 1).then().statusCode(200);
        JsonPath terms = get(accountingA, orgA, order).jsonPath();
        assertThat(terms.getString("customerId")).isEqualTo(second.toString());
        assertThat(terms.getList("versions.reason")).containsExactly("initial_capture", "customer_changed");
        assertThat(terms.getList("versions.billingCurrency")).containsExactly("CAD", "USD");
        assertThat(texts("SELECT action FROM fleetops.audit_event WHERE target_id = ?::uuid AND action LIKE 'order.%' ORDER BY occurred_at",
                order.toString())).containsExactlyInAnyOrder("order.created", "order.customer_set", "order.terms_set",
                        "order.customer_set", "order.terms_set");
    }

    @Test
    void FIN02_anOlderOrderIsReviewedOnceAndNothingIsInvented() throws SQLException {
        UUID customer = customer(orgA, "Valley Grocers", null, null, "{pod}");
        UUID order = order(orgA, "TERMS-4");
        admin("INSERT INTO fleetops.order_customer (organization_id, order_id, customer_id, set_by_membership) VALUES (?, ?, ?, ?)",
                orgA, order, customer, ownerMembershipA);
        JsonPath before = get(accountingA, orgA, order).jsonPath();
        assertThat(before.getBoolean("reviewRequired")).isTrue();
        assertThat(before.getString("current")).isNull();
        assertThat(before.getList("versions")).isEmpty();
        assertThat(amend(accountingA, orgA, order, "entry_error", null, 0).jsonPath().getString("code")).isEqualTo("invalid-reason");
        JsonPath reviewed = amend(accountingA, orgA, order, "reviewed_existing_order", null, 0).then().statusCode(201).extract().jsonPath();
        assertThat(reviewed.getString("current.reason")).isEqualTo("reviewed_existing_order");
        assertThat(reviewed.getString("current.billingCurrency")).isNull(); // the profile had none: nothing is made up
        assertThat(reviewed.getBoolean("reviewRequired")).isFalse();
        // An order with no customer has no terms and can't be reviewed.
        UUID bare = order(orgA, "TERMS-5");
        assertThat(get(accountingA, orgA, bare).jsonPath().getBoolean("reviewRequired")).isFalse();
        assertThat(amend(accountingA, orgA, bare, "reviewed_existing_order", null, 0).jsonPath().getString("code"))
                .isEqualTo("billing-customer-missing");
    }

    @Test
    void SEC08_twoAmendmentsAtOnceGiveOneNewVersionAndOneStaleVersion() throws Exception {
        UUID customer = customer(orgA, "Big Sky Supply Co", "USD", 30, "{pod}");
        UUID order = order(orgA, "TERMS-6");
        setCustomer(dispatcherA, orgA, order, customer, null).then().statusCode(200);
        admin("UPDATE fleetops.customer SET payment_terms_days = 60, version = version + 1 WHERE id = ?", customer);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Response>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                results.add(pool.submit(() -> {
                    go.await();
                    return amend(accountingA, orgA, order, "customer_profile_updated", null, 1);
                }));
            }
            go.countDown();
            List<Integer> codes = new ArrayList<>();
            for (Future<Response> r : results) {
                codes.add(r.get().statusCode());
            }
            assertThat(codes).containsExactlyInAnyOrder(201, 409);
        } finally {
            pool.shutdownNow();
        }
        assertThat(texts("SELECT count(*)::text FROM fleetops.order_commercial_terms WHERE order_id = ?::uuid", order.toString()))
                .containsExactly("2");
    }

    @Test
    void CR14_theSameAmendmentSentTwiceMakesOneVersion() throws SQLException {
        UUID customer = customer(orgA, "Repeat Foods", "CAD", 30, "{pod}");
        UUID order = order(orgA, "TERMS-7");
        setCustomer(dispatcherA, orgA, order, customer, null).then().statusCode(200);
        admin("UPDATE fleetops.customer SET billing_currency = 'USD', version = version + 1 WHERE id = ?", customer);
        String key = UUID.randomUUID().toString();
        Response first = amendWithKey(accountingA, orgA, order, key);
        Response retry = amendWithKey(accountingA, orgA, order, key);
        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(retry.statusCode()).isEqualTo(201);
        assertThat(retry.header("Idempotent-Replay")).isEqualTo("true");
        assertThat(get(accountingA, orgA, order).jsonPath().getList("versions")).hasSize(2);
    }

    @Test
    void SEC06_anotherCompanyCannotReadOrAmendTheseTerms() throws SQLException {
        UUID customer = customer(orgA, "Private Customer", "CAD", 30, "{pod}");
        UUID order = order(orgA, "TERMS-8");
        setCustomer(dispatcherA, orgA, order, customer, null).then().statusCode(200);
        assertThat(get(accountingB, orgB, order).statusCode()).isEqualTo(404);
        assertThat(amend(accountingB, orgB, order, "entry_error", null, 1).statusCode()).isEqualTo(404);
        assertThat(texts("SELECT count(*)::text FROM fleetops.order_commercial_terms WHERE order_id = ?::uuid", order.toString()))
                .containsExactly("1");
    }

    @Test
    void SEC08_termsVersionsCannotBeChangedOrRemoved() throws SQLException {
        UUID customer = customer(orgA, "Locked Customer", "CAD", 30, "{pod}");
        UUID order = order(orgA, "TERMS-9");
        setCustomer(dispatcherA, orgA, order, customer, null).then().statusCode(200);
        try (Connection app = connectAs(APP, APP_PASSWORD); Statement s = app.createStatement()) {
            s.execute("SELECT set_config('app.org_id', '" + orgA + "', false)");
            assertThatThrownBy(() -> s.executeUpdate("UPDATE fleetops.order_commercial_terms SET payment_terms_days = 1"))
                    .hasMessageContaining("permission denied");
            assertThatThrownBy(() -> s.executeUpdate("DELETE FROM fleetops.order_commercial_terms"))
                    .hasMessageContaining("permission denied");
        }
        assertThat(texts("SELECT payment_terms_days::text FROM fleetops.order_commercial_terms WHERE order_id = ?::uuid", order.toString()))
                .containsExactly("30");
    }

    @Test
    void FIN01_chargeAmountsAndHistoryAreBoundToTheOrderTerms() throws SQLException {
        UUID order = order(orgA, "CHARGE-1");
        UUID payer = customer(orgA, "Prairie Foods", "CAD", 30, "{pod}");
        setCustomer(dispatcherA, orgA, order, payer, null).then().statusCode(200);
        UUID charge = UUID.randomUUID();
        UUID reviewer = member(orgA, person("auth0|review-" + shortId()), "accounting");
        String insert = """
                INSERT INTO fleetops.charge (organization_id, id, load_id, order_id, terms_version,
                    charge_type, quantity, unit_amount, currency, taxable, proposed_by, changed_by)
                SELECT organization_id, ?, id, order_id, 1, 'line_haul', ?::numeric, 1.00, ?, false, ?, ?
                FROM fleetops.freight_load WHERE order_id = ?
                """;
        assertThatThrownBy(() -> chargeWrite(insert, charge, "1", "USD", ownerMembershipA, ownerMembershipA, order))
                .isInstanceOf(SQLException.class).hasMessageContaining("review current order terms");
        for (String invalid : List.of("0", "-1", "0.001", "0.1234", "1000000000")) {
            assertThatThrownBy(() -> chargeWrite(insert, charge, invalid, "CAD", ownerMembershipA, ownerMembershipA, order))
                    .isInstanceOf(SQLException.class).hasMessageContaining("check constraint");
        }
        chargeWrite(insert, charge, "0.125", "CAD", ownerMembershipA, ownerMembershipA, order);
        String approve = "UPDATE fleetops.charge SET status = 'approved', version = 2, changed_by = ? WHERE id = ?";
        assertThatThrownBy(() -> chargeWrite(approve, ownerMembershipA, charge))
                .hasMessageContaining("independent approval required");
        chargeWrite(approve, reviewer, charge);
        assertThatThrownBy(() -> chargeWrite(approve, reviewer, charge)).hasMessageContaining("invalid charge identity or version");
        assertThat(texts("""
                SELECT (snapshot->>'status') || ':' || (snapshot->>'amount') FROM fleetops.charge_event
                WHERE charge_id = ?::uuid ORDER BY version
                """, charge.toString())).containsExactly("proposed:0.13", "approved:0.13");
        assertThat(texts("SELECT action FROM fleetops.audit_event WHERE target_id = ?::uuid", charge.toString()))
                .containsExactly("charge.changed", "charge.changed");

        try (Connection app = connectAs(APP, APP_PASSWORD); Statement s = app.createStatement()) {
            s.execute("SELECT set_config('app.org_id', '" + orgB + "', false)");
            for (String table : List.of("charge", "charge_event")) {
                try (ResultSet rows = s.executeQuery("SELECT count(*) FROM fleetops." + table)) {
                    rows.next();
                    assertThat(rows.getInt(1)).isZero();
                }
            }
            s.execute("SELECT set_config('app.org_id', '" + orgA + "', false)");
            assertThatThrownBy(() -> s.executeUpdate("DELETE FROM fleetops.charge_event"))
                    .hasMessageContaining("permission denied");
        }
    }

    @Test
    void FIN04_approvalAfterTermsChangeRechecksTheCurrency() throws SQLException {
        UUID order = order(orgA, "CHARGE-2");
        UUID first = customer(orgA, "First Carrier", "CAD", 30, "{pod}");
        UUID second = customer(orgA, "Second Carrier", "USD", 15, "{pod}");
        setCustomer(dispatcherA, orgA, order, first, null).then().statusCode(200);
        UUID charge = UUID.randomUUID();
        chargeWrite("""
                INSERT INTO fleetops.charge (organization_id, id, load_id, order_id, terms_version,
                    charge_type, unit_amount, currency, taxable, proposed_by, changed_by)
                SELECT organization_id, ?, id, order_id, 1, 'line_haul', 25.00, 'CAD', false, ?, ?
                FROM fleetops.freight_load WHERE order_id = ?
                """, charge, ownerMembershipA, ownerMembershipA, order);
        setCustomer(accountingA, orgA, order, second, 1).then().statusCode(200);
        UUID reviewer = member(orgA, person("auth0|review-" + shortId()), "accounting");
        assertThatThrownBy(() -> chargeWrite("UPDATE fleetops.charge SET status = 'approved', version = 2, changed_by = ? WHERE id = ?",
                reviewer, charge)).hasMessageContaining("review current order terms");
        assertThat(texts("SELECT status FROM fleetops.charge WHERE id = ?::uuid", charge.toString())).containsExactly("proposed");
    }

    private String chargePath() throws SQLException {
        UUID order = order(orgA, "CHARGE-" + shortId());
        UUID payer = customer(orgA, "Example Carrier", "CAD", 30, "{pod}");
        setCustomer(dispatcherA, orgA, order, payer, null).then().statusCode(200);
        String load = texts("SELECT id::text FROM fleetops.freight_load WHERE order_id = ?::uuid", order.toString()).getFirst();
        return "/api/v1/loads/" + load + "/charges";
    }

    private Response command(String subject, String path, Object body, UUID key) {
        return as(subject, orgA).header("Idempotency-Key", key.toString()).contentType(ContentType.JSON)
                .body(body).post(path);
    }

    private static Map<String, Object> proposal() {
        Map<String, Object> line = new HashMap<>();
        line.put("type", "toll");
        line.put("unitAmount", "12.50");
        line.put("currency", "CAD");
        line.put("termsVersion", 1);
        line.put("taxable", false);
        line.put("evidence", Map.of("reference", "AB-157"));
        return line;
    }

    @Test
    void FIN01_retriesAndDuplicateReview() throws SQLException {
        String path = chargePath();
        UUID key = UUID.randomUUID();
        Map<String, Object> line = proposal();
        String id = command(dispatcherA, path, line, key).then().statusCode(201).extract().path("id");
        assertThat(command(dispatcherA, path, line, key).then().statusCode(201).extract().asString()).contains(id);
        line.put("evidence", Map.of("reference", " ab-157 "));
        assertThat(command(dispatcherA, path, line, UUID.randomUUID()).then().statusCode(409)
                .extract().jsonPath().getList("matches", String.class)).containsExactly(id);
        line.put("confirmDuplicate", true);
        line.put("duplicateReason", "Second toll on return trip");
        command(dispatcherA, path, line, UUID.randomUUID()).then().statusCode(201);
        line.put("currency", "USD");
        command(dispatcherA, path, line, UUID.randomUUID()).then().statusCode(409);
        assertThat(texts("SELECT status FROM fleetops.charge WHERE organization_id = ?::uuid", orgA.toString()))
                .containsExactly("proposed", "proposed");
    }

    @Test
    void FIN04_versionedDecisionsRequireIndependentApproval() throws Exception {
        String path = chargePath();
        Map<String, Object> line = proposal();
        String id = command(accountingA, path, line, UUID.randomUUID()).then().statusCode(201).extract().path("id");
        String approval = path + "/" + id + "/approve";
        Map<String, Integer> version = Map.of("expectedVersion", 1);
        command(accountingA, approval, version, UUID.randomUUID()).then().statusCode(409);
        command(dispatcherA, approval, version, UUID.randomUUID()).then().statusCode(403);
        String reviewer = "auth0|accounting-" + shortId();
        member(orgA, person(reviewer), "accounting");
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Integer> submit = () -> {
                start.await();
                return command(reviewer, approval, version, UUID.randomUUID()).statusCode();
            };
            Future<Integer> first = pool.submit(submit);
            Future<Integer> second = pool.submit(submit);
            start.countDown();
            assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(200, 409);
        }
        command(reviewer, path + "/" + id + "/void", Map.of("expectedVersion", 2), UUID.randomUUID())
                .then().statusCode(400);
        command(reviewer, path + "/" + id + "/void", Map.of("expectedVersion", 2, "reason", "Receipt cancelled"),
                UUID.randomUUID()).then().statusCode(200);
        assertThat(texts("SELECT snapshot->>'status' FROM fleetops.charge_event WHERE charge_id = ?::uuid ORDER BY version", id))
                .containsExactly("proposed", "approved", "voided");
    }

    @Test
    void FIN04_rejectReviseEditAndWithdraw() throws SQLException {
        String path = chargePath();
        Map<String, Object> line = proposal();
        String id = command(dispatcherA, path, line, UUID.randomUUID()).then().statusCode(201).extract().path("id");
        command(accountingA, path + "/" + id + "/reject", Map.of("expectedVersion", 1, "reason", "wrong_amount"),
                UUID.randomUUID()).then().statusCode(200);
        line.put("revisesChargeId", id);
        line.put("unitAmount", "14.50");
        String revised = command(dispatcherA, path, line, UUID.randomUUID()).then().statusCode(201).extract().path("id");
        line.remove("revisesChargeId");
        line.put("expectedVersion", 1);
        line.put("unitAmount", "15.50");
        as(dispatcherA, orgA).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(line).put(path + "/" + revised).then().statusCode(200);
        command(dispatcherA, path + "/" + revised + "/withdraw", Map.of("expectedVersion", 2), UUID.randomUUID())
                .then().statusCode(200);
        assertThat(texts("SELECT revises_charge_id::text FROM fleetops.charge WHERE id = ?::uuid", revised)).containsExactly(id);
    }

    // Exercise the database as a fixture writer with
    // the same transaction-local tenant context that the history trigger receives from the API.
    private void chargeWrite(String sql, Object... params) throws SQLException {
        try (Connection c = connectAsAdministrator()) {
            c.setAutoCommit(false);
            try (PreparedStatement context = c.prepareStatement("SELECT set_config('app.org_id', ?, true)");
                    PreparedStatement command = c.prepareStatement(sql)) {
                context.setString(1, orgA.toString());
                context.execute();
                for (int i = 0; i < params.length; i++) {
                    command.setObject(i + 1, params[i]);
                }
                command.executeUpdate();
                c.commit();
            }
        }
    }

    // ---- helpers -----------------------------------------------------------------------------

    private static Response get(String subject, UUID organization, UUID order) {
        return as(subject, organization).get("/api/v1/orders/" + order + "/terms");
    }

    private static Response amend(String subject, UUID organization, UUID order, String reason, String explanation, int expectedVersion) {
        Map<String, Object> body = new HashMap<>();
        body.put("reason", reason);
        body.put("expectedVersion", expectedVersion);
        if (explanation != null) {
            body.put("explanation", explanation);
        }
        return as(subject, organization).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON).body(body)
                .post("/api/v1/orders/" + order + "/terms");
    }

    private static Response amendWithKey(String subject, UUID organization, UUID order, String key) {
        return as(subject, organization).header("Idempotency-Key", key).contentType(ContentType.JSON)
                .body(Map.of("reason", "customer_profile_updated", "expectedVersion", 1)).post("/api/v1/orders/" + order + "/terms");
    }

    private static Response setCustomer(String subject, UUID organization, UUID order, UUID customer, Integer expectedTermsVersion) {
        Map<String, Object> body = new HashMap<>();
        body.put("customerId", customer.toString());
        if (expectedTermsVersion != null) {
            body.put("expectedTermsVersion", expectedTermsVersion);
        }
        return as(subject, organization).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON).body(body)
                .put("/api/v1/orders/" + order + "/customer");
    }

    private static io.restassured.specification.RequestSpecification as(String subject, UUID organization) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, organization.toString());
    }

    private UUID customer(UUID org, String name, String currency, Integer terms, String documents) throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.customer (id, organization_id, legal_name, billing_currency, payment_terms_days, required_documents, "
                + "created_by_membership, updated_by_membership) VALUES (?, ?, ?, ?::text, ?::integer, ?::text[], ?, ?)",
                id, org, name, currency, terms, documents, ownerMembershipA, ownerMembershipA);
        return id;
    }

    private UUID customerOf(UUID order) throws SQLException {
        return UUID.fromString(texts("SELECT customer_id::text FROM fleetops.order_customer WHERE order_id = ?::uuid", order.toString()).get(0));
    }

    /** A synthetic order (with its load and stops) in {@code organization}, made by an owner member there. */
    private static UUID order(UUID organization, String reference) throws SQLException {
        UUID creator = member(organization, person("auth0|terms-maker-" + shortId()), "owner");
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
                List<String> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
                return out;
            }
        }
    }

    private static UUID organization() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "terms-" + shortId());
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
