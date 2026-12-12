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
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.platform.authorization.RolePermissions;
import ca.fleetops.testsupport.PostgresIntegrationTest;
import ca.fleetops.testsupport.TestIssuer;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;

/**
 * WF-04 A3a (#122; ADR-0023 with the #121 decisions; FIN-01, FIN-04, CR-14, CR-17, SEC-06, SEC-07, SEC-08): charge lines
 * through the HTTP API with real PostgreSQL. Synthetic data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ChargeApiTest extends PostgresIntegrationTest {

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
    private UUID ownerMembership;
    private UUID accountingMembership;
    private String owner;
    private String dispatcher;
    private String accounting;
    private String accounting2;
    private String accountingB;

    @BeforeEach
    void syntheticCarriers() throws SQLException {
        RestAssured.port = port;
        orgA = organization();
        orgB = organization();
        owner = "auth0|chg-owner-" + shortId();
        dispatcher = "auth0|chg-disp-" + shortId();
        accounting = "auth0|chg-acc-" + shortId();
        accounting2 = "auth0|chg-acc2-" + shortId();
        accountingB = "auth0|chg-b-" + shortId();
        ownerMembership = member(orgA, person(owner), "owner");
        member(orgA, person(dispatcher), "dispatcher");
        accountingMembership = member(orgA, person(accounting), "accounting");
        member(orgA, person(accounting2), "accounting");
        member(orgB, person(accountingB), "accounting");
    }

    @Test
    void FIN04_aChargeIsProposedApprovedAndItsHistoryKept() throws SQLException {
        UUID load = loadWithTerms(orgA, "CAD");
        JsonPath proposed = propose(dispatcher, orgA, load, detention("2.5", "75.00", null)).then().statusCode(201).extract().jsonPath();
        assertThat(proposed.getString("status")).isEqualTo("proposed");
        assertThat(proposed.getString("amount")).isEqualTo("187.50");
        assertThat(proposed.getString("quantity")).isEqualTo("2.500");
        String id = proposed.getString("chargeId");
        assertThat(approve(dispatcher, orgA, id, 0, null).statusCode()).isEqualTo(403); // dispatchers propose, never approve

        JsonPath approved = approve(accounting, orgA, id, 0, null).then().statusCode(200).extract().jsonPath();
        assertThat(approved.getString("status")).isEqualTo("approved");
        assertThat(approved.getInt("approvedTermsVersion")).isEqualTo(1);
        assertThat(approved.getBoolean("selfApproved")).isFalse();
        JsonPath detail = as(dispatcher, orgA).get("/api/v1/charges/" + id).then().statusCode(200).extract().jsonPath();
        assertThat(detail.getList("history.action")).containsExactly("proposed", "approved");
        JsonPath list = as(accounting, orgA).get("/api/v1/loads/" + load + "/charges").jsonPath();
        assertThat(list.getList("totals.currency")).containsExactly("CAD");
        assertThat(list.getList("totals.approved")).containsExactly("187.50");
        assertThat(texts("SELECT action FROM fleetops.audit_event WHERE target_id = ?::uuid ORDER BY occurred_at", id))
                .containsExactly("charge.proposed", "charge.approved");
    }

    @Test
    void FIN04_nobodyApprovesTheirOwnChargeWhenOthersCan() throws SQLException {
        UUID load = loadWithTerms(orgA, "CAD");
        String id = propose(accounting, orgA, load, lineHaul("2800.00")).then().statusCode(201).extract().path("chargeId");
        Response own = approve(accounting, orgA, id, 0, "I am sure");
        assertThat(own.statusCode()).isEqualTo(403);
        assertThat(own.jsonPath().getString("code")).isEqualTo("self-approval-not-allowed");
        // With several possible approvers the exception can't even be turned on.
        Response policy = setPolicy(owner, orgA, true, "We are small", 0);
        assertThat(policy.jsonPath().getString("code")).isEqualTo("sole-approver-required");
        approve(accounting2, orgA, id, 0, null).then().statusCode(200);
    }

    @Test
    void FIN04_theSoleApproverExceptionIsOffByDefaultAuditedAndFlagged() throws SQLException {
        UUID small = organization();
        String soleOwner = "auth0|chg-sole-" + shortId();
        member(small, person(soleOwner), "owner");
        member(small, person("auth0|chg-driver-" + shortId()), "driver");
        UUID load = loadWithTermsIn(small, "CAD");
        String id = propose(soleOwner, small, load, lineHaul("1900.00")).then().statusCode(201).extract().path("chargeId");
        assertThat(as(soleOwner, small).get("/api/v1/billing/policy").jsonPath().getBoolean("selfApprovalEnabled")).isFalse();
        assertThat(approve(soleOwner, small, id, 0, "Only me").jsonPath().getString("code")).isEqualTo("self-approval-not-allowed");

        assertThat(setPolicy(soleOwner, small, true, null, 0).jsonPath().getString("code")).isEqualTo("invalid-reason");
        JsonPath on = setPolicy(soleOwner, small, true, "I run dispatch and accounting alone", 0).then().statusCode(200).extract().jsonPath();
        assertThat(on.getBoolean("selfApprovalEnabled")).isTrue();
        assertThat(on.getInt("eligibleApprovers")).isEqualTo(1);
        assertThat(approve(soleOwner, small, id, 0, null).jsonPath().getString("code")).isEqualTo("self-approval-reason-required");
        JsonPath approved = approve(soleOwner, small, id, 0, "Checked the rate confirmation").then().statusCode(200).extract().jsonPath();
        assertThat(approved.getBoolean("selfApproved")).isTrue();
        assertThat(approved.getString("selfApprovalReason")).isEqualTo("Checked the rate confirmation");
        assertThat(as(soleOwner, small).get("/api/v1/charges/" + id).jsonPath().getList("history.action")).containsExactly("proposed", "self_approved");
        assertThat(texts("SELECT action FROM fleetops.audit_event WHERE organization_id = ?::uuid AND (action LIKE 'billing.%' OR action LIKE 'charge.%') "
                + "ORDER BY occurred_at", small.toString())).containsExactly("charge.proposed", "billing.self_approval_enabled", "charge.self_approved");
    }

    @Test
    void FIN04_anotherApproverSuspendsTheExceptionUntilItIsTurnedOnAgain() throws SQLException {
        UUID small = organization();
        String soleOwner = "auth0|chg-sole-" + shortId();
        member(small, person(soleOwner), "owner");
        UUID helper = member(small, person("auth0|chg-help-" + shortId()), "driver");
        UUID load = loadWithTermsIn(small, "CAD");
        setPolicy(soleOwner, small, true, "Only one approver here", 0).then().statusCode(200);

        admin("INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, 'accounting')", small, helper);
        JsonPath suspended = as(soleOwner, small).get("/api/v1/billing/policy").jsonPath();
        assertThat(suspended.getBoolean("selfApprovalEnabled")).isFalse();
        assertThat(suspended.getString("suspendedAt")).isNotNull();
        String id = propose(soleOwner, small, load, lineHaul("1500.00")).then().statusCode(201).extract().path("chargeId");
        assertThat(approve(soleOwner, small, id, 0, "Still me").jsonPath().getString("code")).isEqualTo("self-approval-not-allowed");

        // The helper leaves the accounting role: one approver again, but the exception stays off until turned on again.
        admin("DELETE FROM fleetops.membership_role WHERE membership_id = ? AND role = 'accounting'", helper);
        assertThat(approve(soleOwner, small, id, 0, "Still me").jsonPath().getString("code")).isEqualTo("self-approval-not-allowed");
        int version = as(soleOwner, small).get("/api/v1/billing/policy").jsonPath().getInt("version");
        setPolicy(soleOwner, small, true, "Helper left accounting", version).then().statusCode(200);
        approve(soleOwner, small, id, 0, "Checked the receipt").then().statusCode(200);
        assertThat(texts("SELECT action FROM fleetops.audit_event WHERE organization_id = ?::uuid AND action LIKE 'billing.%' ORDER BY occurred_at",
                small.toString())).containsExactly("billing.self_approval_enabled", "billing.self_approval_suspended", "billing.self_approval_enabled");
    }

    @Test
    void FIN04_aMembershipChangeAtTheSameTimeCannotBypassSeparation() throws Exception {
        UUID small = organization();
        String soleOwner = "auth0|chg-sole-" + shortId();
        member(small, person(soleOwner), "owner");
        UUID helper = member(small, person("auth0|chg-help-" + shortId()), "driver");
        UUID load = loadWithTermsIn(small, "CAD");
        setPolicy(soleOwner, small, true, "Only one approver here", 0).then().statusCode(200);
        String id = propose(soleOwner, small, load, lineHaul("1500.00")).then().statusCode(201).extract().path("chargeId");

        // A second approver is being added in a transaction that is still open while the owner approves.
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection change = connectAsAdministrator()) {
            change.setAutoCommit(false);
            try (PreparedStatement s = change.prepareStatement(
                    "INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, 'accounting')")) {
                s.setObject(1, small);
                s.setObject(2, helper);
                s.executeUpdate();
            }
            Future<Response> approval = pool.submit(() -> approve(soleOwner, small, id, 0, "Racing the change"));
            Thread.sleep(500); // the approval now waits for the policy row
            assertThat(approval.isDone()).isFalse();
            change.commit();
            Response answer = approval.get(30, TimeUnit.SECONDS);
            assertThat(answer.statusCode()).isEqualTo(403);
            assertThat(answer.jsonPath().getString("code")).isEqualTo("self-approval-not-allowed");
        } finally {
            pool.shutdownNow();
        }
        assertThat(texts("SELECT status FROM fleetops.charge WHERE id = ?::uuid", id)).containsExactly("proposed");
    }

    @Test
    void FIN04_twoApprovalsAtOnceGiveOneOutcome() throws Exception {
        UUID load = loadWithTerms(orgA, "CAD");
        String id = propose(dispatcher, orgA, load, lineHaul("2800.00")).then().statusCode(201).extract().path("chargeId");
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Response>> results = new ArrayList<>();
            for (String who : List.of(accounting, accounting2)) {
                results.add(pool.submit(() -> {
                    go.await();
                    return approve(who, orgA, id, 0, null);
                }));
            }
            go.countDown();
            List<Integer> codes = new ArrayList<>();
            for (Future<Response> r : results) {
                codes.add(r.get().statusCode());
            }
            assertThat(codes).containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdownNow();
        }
        assertThat(texts("SELECT count(*)::text FROM fleetops.charge_event WHERE charge_id = ?::uuid AND action = 'approved'", id))
                .containsExactly("1");
    }

    @Test
    void CR14_theSameProposalSentTwiceMakesOneCharge() throws SQLException {
        UUID load = loadWithTerms(orgA, "CAD");
        String key = UUID.randomUUID().toString();
        Response first = as(dispatcher, orgA).header("Idempotency-Key", key).contentType(ContentType.JSON).body(lineHaul("2800.00"))
                .post("/api/v1/loads/" + load + "/charges");
        Response retry = as(dispatcher, orgA).header("Idempotency-Key", key).contentType(ContentType.JSON).body(lineHaul("2800.00"))
                .post("/api/v1/loads/" + load + "/charges");
        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(retry.header("Idempotent-Replay")).isEqualTo("true");
        assertThat(retry.jsonPath().getString("chargeId")).isEqualTo(first.jsonPath().getString("chargeId"));
        assertThat(as(dispatcher, orgA).get("/api/v1/loads/" + load + "/charges").jsonPath().getList("items")).hasSize(1);
    }

    @Test
    void SEC08_aStaleVersionIsRefusedAndNothingChanges() throws SQLException {
        UUID load = loadWithTerms(orgA, "CAD");
        String id = propose(dispatcher, orgA, load, lineHaul("2800.00")).then().statusCode(201).extract().path("chargeId");
        Map<String, Object> changed = lineHaul("2850.00");
        changed.put("version", 0);
        update(dispatcher, orgA, id, changed).then().statusCode(200);
        changed.put("unitAmount", "9999.00");
        Response stale = update(dispatcher, orgA, id, changed);
        assertThat(stale.jsonPath().getString("code")).isEqualTo("stale-version");
        assertThat(stale.jsonPath().getInt("currentVersion")).isEqualTo(1);
        assertThat(approve(accounting, orgA, id, 0, null).jsonPath().getString("code")).isEqualTo("stale-version");
        assertThat(as(accounting, orgA).get("/api/v1/charges/" + id).jsonPath().getString("charge.amount")).isEqualTo("2850.00");
        // Once approved, it can't be edited any more.
        approve(accounting, orgA, id, 1, null).then().statusCode(200);
        changed.put("version", 2);
        assertThat(update(dispatcher, orgA, id, changed).jsonPath().getString("code")).isEqualTo("charge-not-proposed");
    }

    @Test
    void FIN04_aPossibleDuplicateNeedsAConfirmationButDetentionAtAnotherStopIsNot() throws SQLException {
        UUID load = loadWithTerms(orgA, "CAD");
        List<String> stops = texts("SELECT id::text FROM fleetops.load_stop WHERE load_id = ?::uuid ORDER BY sequence", load.toString());
        propose(dispatcher, orgA, load, detention("2.5", "75.00", stops.get(1))).then().statusCode(201);
        Response again = propose(accounting, orgA, load, detention("2.5", "75.00", stops.get(1)));
        assertThat(again.statusCode()).isEqualTo(409);
        assertThat(again.jsonPath().getString("code")).isEqualTo("possible-duplicate");
        assertThat(again.jsonPath().getList("matches.reason")).containsExactly("same-stop");
        // Same amount at the other stop is a different charge.
        propose(accounting, orgA, load, detention("2.5", "75.00", stops.get(0))).then().statusCode(201);
        // Confirming needs a reason; with one it is saved and marked.
        Map<String, Object> confirmed = detention("1", "75.00", stops.get(1));
        confirmed.put("confirmDuplicate", true);
        assertThat(propose(accounting, orgA, load, confirmed).jsonPath().getList("errors.field")).contains("duplicateReason");
        confirmed.put("duplicateReason", "Second wait after the dock reopened");
        assertThat(propose(accounting, orgA, load, confirmed).then().statusCode(201).extract().jsonPath().getBoolean("duplicateConfirmed")).isTrue();
        // Two tolls with different receipt numbers are fine; the same receipt number is not.
        propose(dispatcher, orgA, load, tolls("12.40", "R-1001")).then().statusCode(201);
        propose(dispatcher, orgA, load, tolls("12.40", "R-1002")).then().statusCode(201);
        assertThat(propose(dispatcher, orgA, load, tolls("8.00", "r-1001")).jsonPath().getList("matches.reason")).containsExactly("same-reference");
    }

    @Test
    void FIN02_rejectedAndVoidedChargesNeverCountAndARevisionPointsToTheRejectedOne() throws SQLException {
        UUID load = loadWithTerms(orgA, "CAD");
        String detention = propose(dispatcher, orgA, load, detention("2.5", "75.00", null)).then().statusCode(201).extract().path("chargeId");
        assertThat(reject(accounting, orgA, detention, 0, null, null).jsonPath().getString("code")).isEqualTo("invalid-reason");
        assertThat(reject(accounting, orgA, detention, 0, "other", null).jsonPath().getString("code")).isEqualTo("invalid-reason");
        reject(accounting, orgA, detention, 0, "wrong_amount", null).then().statusCode(200);

        Map<String, Object> revision = detention("2.25", "75.00", null);
        revision.put("revisesChargeId", detention);
        JsonPath revised = propose(dispatcher, orgA, load, revision).then().statusCode(201).extract().jsonPath();
        assertThat(revised.getString("revisesChargeId")).isEqualTo(detention);
        assertThat(revised.getString("amount")).isEqualTo("168.75");
        assertThat(propose(dispatcher, orgA, load, revision).jsonPath().getString("code")).isEqualTo("charge-already-revised");
        Map<String, Object> badRevision = lineHaul("100.00");
        badRevision.put("revisesChargeId", revised.getString("chargeId"));
        assertThat(propose(dispatcher, orgA, load, badRevision).jsonPath().getString("code")).isEqualTo("charge-not-revisable");

        String lineHaul = propose(dispatcher, orgA, load, lineHaul("2800.00")).then().statusCode(201).extract().path("chargeId");
        approve(accounting, orgA, lineHaul, 0, null).then().statusCode(200);
        approve(accounting, orgA, revised.getString("chargeId"), 0, null).then().statusCode(200);
        assertThat(voidCharge(accounting, orgA, lineHaul, 1, "other", null).jsonPath().getString("code")).isEqualTo("invalid-reason");
        voidCharge(accounting, orgA, lineHaul, 1, "entry_error", null).then().statusCode(200);
        assertThat(voidCharge(accounting, orgA, lineHaul, 2, "entry_error", null).jsonPath().getString("code")).isEqualTo("charge-not-approved");

        JsonPath list = as(accounting, orgA).get("/api/v1/loads/" + load + "/charges").jsonPath();
        assertThat(list.getList("items.status")).containsExactly("rejected", "approved", "voided");
        assertThat(list.getList("totals.approved")).containsExactly("168.75"); // the rejected and voided lines count nowhere
        assertThat(list.getList("totals.proposed")).containsExactly("0.00");
    }

    @Test
    void CR17_theChargeCurrencyMustMatchTheOrderTermsBeforeApproval() throws SQLException {
        UUID load = loadWithTerms(orgA, "CAD");
        Map<String, Object> usd = lineHaul("2800.00");
        usd.put("currency", "USD");
        assertThat(propose(dispatcher, orgA, load, usd).jsonPath().getString("code")).isEqualTo("currency-mismatch");

        // An order without terms: proposing is allowed, approving is not.
        UUID bare = bareLoad(orgA);
        String early = propose(dispatcher, orgA, bare, lineHaul("1000.00")).then().statusCode(201).extract().path("chargeId");
        assertThat(approve(accounting, orgA, early, 0, null).jsonPath().getString("code")).isEqualTo("order-terms-required");

        // Approval against superseded terms: the terms move to USD after the CAD charge was proposed.
        String cad = propose(dispatcher, orgA, load, lineHaul("2800.00")).then().statusCode(201).extract().path("chargeId");
        UUID customer = UUID.fromString(texts("SELECT oc.customer_id::text FROM fleetops.order_customer oc JOIN fleetops.freight_load l "
                + "ON l.order_id = oc.order_id WHERE l.id = ?::uuid", load.toString()).get(0));
        admin("UPDATE fleetops.customer SET billing_currency = 'USD', version = version + 1 WHERE id = ?", customer);
        UUID order = orderOfLoad(load);
        as(accounting, orgA).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("reason", "customer_profile_updated", "expectedVersion", 1)).post("/api/v1/orders/" + order + "/terms")
                .then().statusCode(201);
        assertThat(approve(accounting, orgA, cad, 0, null).jsonPath().getString("code")).isEqualTo("currency-mismatch");
    }

    @Test
    void FIN01_moneyIsExactAndInvalidInputIsListedAndNothingSaved() throws SQLException {
        UUID load = loadWithTerms(orgA, "CAD");
        Map<String, Object> tiny = tolls("1.00", null);
        tiny.put("quantity", 0.125);
        assertThat(propose(dispatcher, orgA, load, tiny).then().statusCode(201).extract().jsonPath().getString("amount")).isEqualTo("0.13");
        Map<String, Object> bad = new HashMap<>(Map.of("type", "border_fee", "quantity", "1.2345", "unitAmount", "0", "currency", "EUR"));
        Response refused = propose(dispatcher, orgA, load, bad);
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.jsonPath().getString("code")).isEqualTo("invalid-charge");
        assertThat(refused.jsonPath().getList("errors.field")).contains("type", "currency", "taxable", "quantity");
        Map<String, Object> huge = tolls("999999999999.99", null);
        huge.put("quantity", "2");
        assertThat(propose(dispatcher, orgA, load, huge).jsonPath().getList("errors.code")).containsExactly("too-large");
        Map<String, Object> other = tolls("5.00", null);
        other.put("type", "other");
        assertThat(propose(dispatcher, orgA, load, other).jsonPath().getList("errors.code")).containsExactly("required-for-other");
        assertThat(as(dispatcher, orgA).get("/api/v1/loads/" + load + "/charges").jsonPath().getList("items")).hasSize(1);
    }

    @Test
    void SEC06_anotherCompanyCanNeitherSeeNorDecideTheseCharges() throws SQLException {
        UUID load = loadWithTerms(orgA, "CAD");
        String id = propose(dispatcher, orgA, load, lineHaul("2800.00")).then().statusCode(201).extract().path("chargeId");
        assertThat(as(accountingB, orgB).get("/api/v1/charges/" + id).statusCode()).isEqualTo(404);
        assertThat(as(accountingB, orgB).get("/api/v1/loads/" + load + "/charges").statusCode()).isEqualTo(404);
        assertThat(approve(accountingB, orgB, id, 0, null).statusCode()).isEqualTo(404);
        assertThat(propose(accountingB, orgB, load, lineHaul("1.00")).statusCode()).isEqualTo(404);
        assertThat(texts("SELECT status FROM fleetops.charge WHERE id = ?::uuid", id)).containsExactly("proposed");
    }

    @Test
    void SEC08_chargeHistoryAndDecisionsCannotBeRewritten() throws SQLException {
        UUID load = loadWithTerms(orgA, "CAD");
        String id = propose(dispatcher, orgA, load, lineHaul("2800.00")).then().statusCode(201).extract().path("chargeId");
        approve(accounting, orgA, id, 0, null).then().statusCode(200);
        try (Connection app = connectAs(APP, APP_PASSWORD); Statement s = app.createStatement()) {
            s.execute("SELECT set_config('app.org_id', '" + orgA + "', false)");
            assertThatThrownBy(() -> s.executeUpdate("UPDATE fleetops.charge_event SET action = 'updated'")).hasMessageContaining("permission denied");
            assertThatThrownBy(() -> s.executeUpdate("DELETE FROM fleetops.charge")).hasMessageContaining("permission denied");
            assertThatThrownBy(() -> s.executeUpdate("UPDATE fleetops.charge SET quantity = 2, amount = 5600.00, version = version + 1 WHERE id = '" + id + "'"))
                    .hasMessageContaining("cannot become");
            assertThatThrownBy(() -> s.executeUpdate("UPDATE fleetops.charge SET decided_by_membership = '" + ownerMembership
                    + "', version = version + 1 WHERE id = '" + id + "'")).hasMessageContaining("cannot become");
        }
        assertThat(texts("SELECT amount::text FROM fleetops.charge WHERE id = ?::uuid", id)).containsExactly("2800.00");
        assertThat(accountingMembership).isNotNull();
    }

    @Test
    void SEC07_theDatabaseApproverRolesMatchThePermissionMatrix() throws SQLException {
        List<String> sql = texts("SELECT unnest(fleetops.charge_approver_roles()) WHERE ?::text IS NOT NULL ORDER BY 1", "x");
        List<String> matrix = RolePermissions.matrix().keySet().stream().filter(r -> RolePermissions.allows(List.of(r), Permission.CHARGES_APPROVE))
                .sorted().toList();
        assertThat(sql).isEqualTo(matrix);
    }

    // ---- requests ----------------------------------------------------------------------------

    private static Map<String, Object> lineHaul(String unit) {
        return new HashMap<>(Map.of("type", "line_haul", "quantity", "1", "unitAmount", unit, "currency", "CAD", "taxable", true,
                "evidenceNote", "Rate confirmation (synthetic)"));
    }

    private static Map<String, Object> detention(String hours, String rate, String stop) {
        Map<String, Object> body = new HashMap<>(Map.of("type", "detention", "quantity", hours, "unitAmount", rate, "currency", "CAD",
                "taxable", true, "evidenceNote", "Arrival and departure records"));
        if (stop != null) {
            body.put("stopId", stop);
        }
        return body;
    }

    private static Map<String, Object> tolls(String amount, String receipt) {
        Map<String, Object> body = new HashMap<>(Map.of("type", "tolls", "quantity", "1", "unitAmount", amount, "currency", "CAD",
                "taxable", false));
        if (receipt != null) {
            body.put("externalReference", receipt);
        }
        return body;
    }

    private static Response propose(String subject, UUID org, UUID load, Map<String, Object> body) {
        return as(subject, org).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON).body(body)
                .post("/api/v1/loads/" + load + "/charges");
    }

    private static Response update(String subject, UUID org, String charge, Map<String, Object> body) {
        return as(subject, org).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON).body(body)
                .put("/api/v1/charges/" + charge);
    }

    private static Response approve(String subject, UUID org, String charge, int version, String selfReason) {
        Map<String, Object> body = new HashMap<>(Map.of("version", version));
        if (selfReason != null) {
            body.put("selfApprovalReason", selfReason);
        }
        return decide(subject, org, charge, "approve", body);
    }

    private static Response reject(String subject, UUID org, String charge, int version, String reason, String text) {
        return decide(subject, org, charge, "reject", decision(version, reason, text));
    }

    private static Response voidCharge(String subject, UUID org, String charge, int version, String reason, String text) {
        return decide(subject, org, charge, "void", decision(version, reason, text));
    }

    private static Map<String, Object> decision(int version, String reason, String text) {
        Map<String, Object> body = new HashMap<>(Map.of("version", version));
        if (reason != null) {
            body.put("reason", reason);
        }
        if (text != null) {
            body.put("explanation", text);
        }
        return body;
    }

    private static Response decide(String subject, UUID org, String charge, String action, Map<String, Object> body) {
        return as(subject, org).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON).body(body)
                .post("/api/v1/charges/" + charge + "/" + action);
    }

    private static Response setPolicy(String subject, UUID org, boolean enabled, String reason, int version) {
        Map<String, Object> body = new HashMap<>(Map.of("selfApprovalEnabled", enabled, "version", version));
        if (reason != null) {
            body.put("reason", reason);
        }
        return as(subject, org).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON).body(body)
                .put("/api/v1/billing/policy");
    }

    private static io.restassured.specification.RequestSpecification as(String subject, UUID organization) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, organization.toString());
    }

    // ---- synthetic data ----------------------------------------------------------------------

    private UUID loadWithTerms(UUID org, String currency) throws SQLException {
        return withTerms(org, bareLoad(org), currency, owner);
    }

    /** In another organization: its owner sets the customer (capturing terms v1). */
    private UUID loadWithTermsIn(UUID org, String currency) throws SQLException {
        String setter = texts("SELECT e.subject FROM fleetops.external_identity e JOIN fleetops.membership m ON m.user_id = e.user_id "
                + "JOIN fleetops.membership_role r ON r.membership_id = m.id AND r.role = 'owner' WHERE m.organization_id = ?::uuid LIMIT 1",
                org.toString()).get(0);
        return withTerms(org, bareLoad(org), currency, setter);
    }

    private UUID withTerms(UUID org, UUID load, String currency, String setter) throws SQLException {
        UUID maker = UUID.fromString(texts("SELECT created_by_membership::text FROM fleetops.freight_order o JOIN fleetops.freight_load l "
                + "ON l.order_id = o.id WHERE l.id = ?::uuid", load.toString()).get(0));
        UUID customer = UUID.randomUUID();
        admin("INSERT INTO fleetops.customer (id, organization_id, legal_name, billing_currency, payment_terms_days, created_by_membership, "
                + "updated_by_membership) VALUES (?, ?, ?, ?, 30, ?, ?)", customer, org, "Synthetic Customer " + shortId(), currency, maker, maker);
        as(setter, org).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("customerId", customer.toString())).put("/api/v1/orders/" + orderOfLoad(load) + "/customer").then().statusCode(200);
        return load;
    }

    /** A synthetic order with its load and two stops; no customer. */
    private static UUID bareLoad(UUID org) throws SQLException {
        UUID creator = member(org, person("auth0|chg-maker-" + shortId()), "dispatcher");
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
            s.setString(2, "CHG-" + shortId());
            s.setObject(3, creator);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private static UUID orderOfLoad(UUID load) throws SQLException {
        return UUID.fromString(texts("SELECT order_id::text FROM fleetops.freight_load WHERE id = ?::uuid", load.toString()).get(0));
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
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "chg-" + shortId());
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
