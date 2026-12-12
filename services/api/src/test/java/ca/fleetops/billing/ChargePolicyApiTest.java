package ca.fleetops.billing;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
 * WF-04 A3a follow-up (#122; ADR-0023 §6, founder decisions on #121; FIN-04, CR-17, SEC-06, SEC-07, SEC-08): reading a
 * load's charges, and the sole-approver exception, through the HTTP API with real PostgreSQL. Synthetic data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ChargePolicyApiTest extends PostgresIntegrationTest {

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
    private String ownerA;
    private String dispatcherA;
    private String accountingA;
    private String accountingB;

    @BeforeEach
    void syntheticCarriers() throws SQLException {
        RestAssured.port = port;
        orgA = organization();
        orgB = organization();
        ownerA = "auth0|pol-owner-" + shortId();
        dispatcherA = "auth0|pol-disp-" + shortId();
        accountingA = "auth0|pol-acc-" + shortId();
        accountingB = "auth0|pol-b-" + shortId();
        member(orgA, person(ownerA), "owner");
        member(orgA, person(dispatcherA), "dispatcher");
        member(orgA, person(accountingA), "accounting");
        member(orgB, person(accountingB), "accounting");
    }

    @Test
    void FIN04_aLoadsChargesAreListedWithTotalsPerCurrencyAndTheirHistory() throws SQLException {
        UUID load = loadWithTerms(orgA, ownerA, "CAD");
        String kept = propose(dispatcherA, orgA, load, toll("12.50", "R-1")).then().statusCode(201).extract().path("id");
        String dropped = propose(dispatcherA, orgA, load, toll("8.00", "R-2")).then().statusCode(201).extract().path("id");
        decide(accountingA, orgA, load, kept, "approve", Map.of("expectedVersion", 1)).then().statusCode(200);
        decide(accountingA, orgA, load, dropped, "reject", Map.of("expectedVersion", 1, "reason", "wrong_amount")).then().statusCode(200);

        JsonPath list = as(dispatcherA, orgA).get(charges(load)).then().statusCode(200).extract().jsonPath();
        assertThat(list.getList("items.status")).containsExactly("approved", "rejected");
        assertThat(list.getList("items.amount")).containsExactly("12.50", "8.00");
        assertThat(list.getList("totals.currency")).containsExactly("CAD");
        assertThat(list.getList("totals.approved")).containsExactly("12.50"); // the rejected line counts nowhere
        assertThat(list.getList("totals.proposed")).containsExactly("0.00");
        JsonPath detail = as(accountingA, orgA).get(charges(load) + "/" + kept).then().statusCode(200).extract().jsonPath();
        assertThat(detail.getList("history.status")).containsExactly("proposed", "approved");
        assertThat(detail.getList("history.selfApproved")).containsExactly(false, false);
        assertThat(as(accountingA, orgA).get(charges(load) + "/" + UUID.randomUUID()).statusCode()).isEqualTo(404);
    }

    @Test
    void FIN04_withSeveralApproversTheExceptionCannotBeTurnedOnAndOwnChargesNeedAnotherApprover() throws SQLException {
        UUID load = loadWithTerms(orgA, ownerA, "CAD");
        assertThat(as(accountingA, orgA).get("/api/v1/billing/policy").jsonPath().getBoolean("selfApprovalEnabled")).isFalse();
        Response on = setPolicy(ownerA, orgA, true, "We are small", 0);
        assertThat(on.statusCode()).isEqualTo(409);
        assertThat(on.jsonPath().getString("code")).isEqualTo("sole-approver-required");
        assertThat(setPolicy(accountingA, orgA, true, "Me", 0).statusCode()).isEqualTo(403); // owner only
        String own = propose(accountingA, orgA, load, toll("5.00", "R-9")).then().statusCode(201).extract().path("id");
        Response self = decide(accountingA, orgA, load, own, "approve", Map.of("expectedVersion", 1, "selfApprovalReason", "Sure"));
        assertThat(self.jsonPath().getString("code")).isEqualTo("self-approval-not-allowed");
        decide(ownerA, orgA, load, own, "approve", Map.of("expectedVersion", 1)).then().statusCode(200);
    }

    @Test
    void FIN04_theSoleApproverExceptionIsOffByDefaultAuditedAndFlagged() throws SQLException {
        UUID small = organization();
        String owner = "auth0|pol-sole-" + shortId();
        member(small, person(owner), "owner");
        member(small, person("auth0|pol-driver-" + shortId()), "driver");
        UUID load = loadWithTerms(small, owner, "CAD");
        String id = propose(owner, small, load, toll("19.00", "R-3")).then().statusCode(201).extract().path("id");
        assertThat(decide(owner, small, load, id, "approve", Map.of("expectedVersion", 1)).jsonPath().getString("code"))
                .isEqualTo("independent-approval-required");
        assertThat(decide(owner, small, load, id, "approve", Map.of("expectedVersion", 1, "selfApprovalReason", "Only me"))
                .jsonPath().getString("code")).isEqualTo("self-approval-not-allowed");

        assertThat(setPolicy(owner, small, true, null, 0).jsonPath().getString("code")).isEqualTo("invalid-reason");
        JsonPath on = setPolicy(owner, small, true, "I run dispatch and accounting alone", 0).then().statusCode(200).extract().jsonPath();
        assertThat(on.getBoolean("selfApprovalEnabled")).isTrue();
        assertThat(on.getInt("eligibleApprovers")).isEqualTo(1);
        decide(owner, small, load, id, "approve", Map.of("expectedVersion", 1, "selfApprovalReason", "Checked the receipt"))
                .then().statusCode(200);
        JsonPath detail = as(owner, small).get(charges(load) + "/" + id).jsonPath();
        assertThat(detail.getBoolean("charge.selfApproved")).isTrue();
        assertThat(detail.getString("charge.selfApprovalReason")).isEqualTo("Checked the receipt");
        assertThat(detail.getList("history.selfApproved")).containsExactly(false, true);
        assertThat(texts("SELECT action || ':' || coalesce(details->>'code', '-') FROM fleetops.audit_event WHERE organization_id = ?::uuid "
                + "AND (action LIKE 'billing.%' OR action LIKE 'charge.%') ORDER BY occurred_at", small.toString()))
                .containsExactly("charge.changed:proposed", "billing.self_approval_enabled:-", "charge.changed:self_approved");
    }

    @Test
    void FIN04_anotherApproverSuspendsTheExceptionUntilItIsTurnedOnAgain() throws SQLException {
        UUID small = organization();
        String owner = "auth0|pol-sole-" + shortId();
        member(small, person(owner), "owner");
        UUID helper = member(small, person("auth0|pol-help-" + shortId()), "driver");
        UUID load = loadWithTerms(small, owner, "CAD");
        setPolicy(owner, small, true, "Only one approver here", 0).then().statusCode(200);
        admin("INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, 'accounting')", small, helper);
        JsonPath suspended = as(owner, small).get("/api/v1/billing/policy").jsonPath();
        assertThat(suspended.getBoolean("selfApprovalEnabled")).isFalse();
        assertThat(suspended.getString("suspendedAt")).isNotNull();

        String id = propose(owner, small, load, toll("7.00", "R-4")).then().statusCode(201).extract().path("id");
        Map<String, Object> self = Map.of("expectedVersion", 1, "selfApprovalReason", "Still me");
        assertThat(decide(owner, small, load, id, "approve", self).jsonPath().getString("code")).isEqualTo("self-approval-not-allowed");
        // Back to one approver: still off until the owner turns it on again.
        admin("DELETE FROM fleetops.membership_role WHERE membership_id = ? AND role = 'accounting'", helper);
        assertThat(decide(owner, small, load, id, "approve", self).jsonPath().getString("code")).isEqualTo("self-approval-not-allowed");
        int version = as(owner, small).get("/api/v1/billing/policy").jsonPath().getInt("version");
        setPolicy(owner, small, true, "Helper left accounting", version).then().statusCode(200);
        decide(owner, small, load, id, "approve", self).then().statusCode(200);
        assertThat(texts("SELECT action FROM fleetops.audit_event WHERE organization_id = ?::uuid AND action LIKE 'billing.%' ORDER BY occurred_at",
                small.toString())).containsExactly("billing.self_approval_enabled", "billing.self_approval_suspended",
                        "billing.self_approval_enabled");
    }

    @Test
    void FIN04_aMembershipChangeAtTheSameTimeCannotBypassSeparation() throws Exception {
        UUID small = organization();
        String owner = "auth0|pol-sole-" + shortId();
        member(small, person(owner), "owner");
        UUID helper = member(small, person("auth0|pol-help-" + shortId()), "driver");
        UUID load = loadWithTerms(small, owner, "CAD");
        setPolicy(owner, small, true, "Only one approver here", 0).then().statusCode(200);
        String id = propose(owner, small, load, toll("7.00", "R-5")).then().statusCode(201).extract().path("id");

        // A second approver is being added in a transaction that is still open while the owner approves their own charge.
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection change = connectAsAdministrator()) {
            change.setAutoCommit(false);
            try (PreparedStatement s = change.prepareStatement(
                    "INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, 'accounting')")) {
                s.setObject(1, small);
                s.setObject(2, helper);
                s.executeUpdate();
            }
            Future<Response> approval = pool.submit(() -> decide(owner, small, load, id, "approve",
                    Map.of("expectedVersion", 1, "selfApprovalReason", "Racing the change")));
            Thread.sleep(500); // the approval now waits for the policy row
            assertThat(approval.isDone()).isFalse();
            change.commit();
            Response answer = approval.get(30, TimeUnit.SECONDS);
            assertThat(answer.statusCode()).isEqualTo(409);
            assertThat(answer.jsonPath().getString("code")).isEqualTo("self-approval-not-allowed");
        } finally {
            pool.shutdownNow();
        }
        assertThat(texts("SELECT status FROM fleetops.charge WHERE id = ?::uuid", id)).containsExactly("proposed");
    }

    @Test
    void FIN04_turningTheExceptionOnWhileAnApproverIsBeingAddedIsRefused() throws Exception {
        // Both starting points Codex asked for: no policy row yet, and a row that exists but is off.
        for (boolean rowExists : new boolean[] {false, true}) {
            UUID small = organization();
            String owner = "auth0|pol-sole-" + shortId();
            member(small, person(owner), "owner");
            UUID helper = member(small, person("auth0|pol-help-" + shortId()), "driver");
            admin("DELETE FROM fleetops.billing_policy WHERE organization_id = ?", small);
            if (rowExists) {
                admin("INSERT INTO fleetops.billing_policy (organization_id) VALUES (?)", small);
            }
            ExecutorService pool = Executors.newSingleThreadExecutor();
            try (Connection change = connectAsAdministrator()) {
                change.setAutoCommit(false);
                try (PreparedStatement s = change.prepareStatement(
                        "INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, 'accounting')")) {
                    s.setObject(1, small);
                    s.setObject(2, helper);
                    s.executeUpdate();
                }
                Future<Response> activation = pool.submit(() -> setPolicy(owner, small, true, "Only me", 0));
                Thread.sleep(500); // the activation now waits for the policy row the role change locked
                assertThat(activation.isDone()).as("activation waits (row exists: %s)", rowExists).isFalse();
                change.commit();
                Response answer = activation.get(30, TimeUnit.SECONDS);
                assertThat(answer.statusCode()).as("row exists: %s", rowExists).isEqualTo(409);
                assertThat(answer.jsonPath().getString("code")).isEqualTo("sole-approver-required");
            } finally {
                pool.shutdownNow();
            }
            assertThat(texts("SELECT self_approval_enabled::text FROM fleetops.billing_policy WHERE organization_id = ?::uuid",
                    small.toString())).containsExactly("false");
        }
    }

    @Test
    void FIN04_anApproverAddedWhileTheExceptionIsBeingTurnedOnSuspendsIt() throws Exception {
        UUID small = organization();
        member(small, person("auth0|pol-sole-" + shortId()), "owner");
        UUID owner = UUID.fromString(texts("SELECT m.id::text FROM fleetops.membership m JOIN fleetops.membership_role r "
                + "ON r.membership_id = m.id AND r.role = 'owner' WHERE m.organization_id = ?::uuid", small.toString()).getFirst());
        UUID helper = member(small, person("auth0|pol-help-" + shortId()), "driver");
        ExecutorService pool = Executors.newSingleThreadExecutor();
        // An activation in progress holds the policy row, as the API's activation does before it counts approvers.
        try (Connection activation = connectAsAdministrator()) {
            activation.setAutoCommit(false);
            try (PreparedStatement lock = activation.prepareStatement(
                    "SELECT 1 FROM fleetops.billing_policy WHERE organization_id = ? FOR UPDATE");
                    PreparedStatement turnOn = activation.prepareStatement("UPDATE fleetops.billing_policy SET self_approval_enabled = true, "
                            + "sole_approver_membership = ?, change_reason = 'Only me', version = version + 1 WHERE organization_id = ?")) {
                lock.setObject(1, small);
                lock.executeQuery().close();
                turnOn.setObject(1, owner);
                turnOn.setObject(2, small);
                turnOn.executeUpdate();
            }
            Future<?> roleChange = pool.submit(() -> {
                admin("INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, 'accounting')", small, helper);
                return null;
            });
            Thread.sleep(500); // the role change now waits for the policy row
            assertThat(roleChange.isDone()).isFalse();
            activation.commit();
            roleChange.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertThat(texts("SELECT self_approval_enabled::text || ' ' || (suspended_at IS NOT NULL)::text FROM fleetops.billing_policy "
                + "WHERE organization_id = ?::uuid", small.toString())).containsExactly("false true");
        assertThat(texts("SELECT action FROM fleetops.audit_event WHERE organization_id = ?::uuid AND action LIKE 'billing.%' ORDER BY occurred_at",
                small.toString())).containsExactly("billing.self_approval_enabled", "billing.self_approval_suspended");
    }

    @Test
    void FIN04_withdrawalAndRejectionStayDistinctActions() throws SQLException {
        UUID load = loadWithTerms(orgA, ownerA, "CAD");
        String withdrawn = propose(dispatcherA, orgA, load, toll("4.00", "W-1")).then().statusCode(201).extract().path("id");
        String rejected = propose(dispatcherA, orgA, load, toll("6.00", "W-2")).then().statusCode(201).extract().path("id");
        // Only the proposer withdraws; withdrawing needs no reason.
        assertThat(decide(accountingA, orgA, load, withdrawn, "withdraw", Map.of("expectedVersion", 1)).statusCode()).isEqualTo(403);
        decide(dispatcherA, orgA, load, withdrawn, "withdraw", Map.of("expectedVersion", 1)).then().statusCode(200);
        // Only an approver rejects, and a rejection needs a reason code.
        assertThat(decide(dispatcherA, orgA, load, rejected, "reject", Map.of("expectedVersion", 1, "reason", "wrong_amount")).statusCode())
                .isEqualTo(403);
        assertThat(decide(accountingA, orgA, load, rejected, "reject", Map.of("expectedVersion", 1)).statusCode()).isEqualTo(400);
        decide(accountingA, orgA, load, rejected, "reject", Map.of("expectedVersion", 1, "reason", "wrong_amount")).then().statusCode(200);

        JsonPath list = as(dispatcherA, orgA).get(charges(load)).jsonPath();
        assertThat(list.getList("items.status")).containsExactly("withdrawn", "rejected");
        assertThat(list.getList("items.reason")).containsExactly(null, "wrong_amount");
        assertThat(list.getList("totals.approved")).containsExactly("0.00");
        assertThat(list.getList("totals.proposed")).containsExactly("0.00");
        // Only a rejected charge can be revised; a withdrawn one can't.
        Map<String, Object> revision = toll("6.50", "W-3");
        revision.put("revisesChargeId", withdrawn);
        assertThat(propose(dispatcherA, orgA, load, revision).jsonPath().getString("code")).isEqualTo("invalid-revision");
        revision.put("revisesChargeId", rejected);
        propose(dispatcherA, orgA, load, revision).then().statusCode(201);
    }

    @Test
    void SEC06_anotherCompanyCanNeitherReadTheseChargesNorTheirPolicy() throws SQLException {
        UUID load = loadWithTerms(orgA, ownerA, "CAD");
        String id = propose(dispatcherA, orgA, load, toll("3.00", "R-6")).then().statusCode(201).extract().path("id");
        assertThat(as(accountingB, orgB).get(charges(load)).statusCode()).isEqualTo(404);
        assertThat(as(accountingB, orgB).get(charges(load) + "/" + id).statusCode()).isEqualTo(404);
        assertThat(as(accountingB, orgA).get("/api/v1/billing/policy").statusCode()).isEqualTo(404);
        assertThat(as(accountingB, orgB).get("/api/v1/billing/policy").jsonPath().getInt("eligibleApprovers")).isEqualTo(1);
    }

    @Test
    void SEC07_theDatabaseApproverRolesMatchThePermissionMatrix() throws SQLException {
        List<String> sql = texts("SELECT unnest(fleetops.charge_approver_roles()) AS role WHERE ?::text IS NOT NULL ORDER BY role", "x");
        List<String> matrix = RolePermissions.matrix().keySet().stream()
                .filter(role -> RolePermissions.allows(List.of(role), Permission.CHARGES_APPROVE)).sorted().toList();
        assertThat(sql).isEqualTo(matrix);
    }

    // ---- requests ----------------------------------------------------------------------------

    private static String charges(UUID load) {
        return "/api/v1/loads/" + load + "/charges";
    }

    private static Map<String, Object> toll(String amount, String reference) {
        Map<String, Object> line = new HashMap<>();
        line.put("type", "toll");
        line.put("unitAmount", amount);
        line.put("currency", "CAD");
        line.put("termsVersion", 1);
        line.put("taxable", false);
        line.put("evidence", Map.of("reference", reference));
        return line;
    }

    private static Response propose(String subject, UUID org, UUID load, Map<String, Object> body) {
        return as(subject, org).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON).body(body)
                .post(charges(load));
    }

    private static Response decide(String subject, UUID org, UUID load, String charge, String action, Map<String, Object> body) {
        return as(subject, org).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON).body(body)
                .post(charges(load) + "/" + charge + "/" + action);
    }

    private static Response setPolicy(String subject, UUID org, boolean enabled, String reason, int version) {
        Map<String, Object> body = new HashMap<>(Map.of("selfApprovalEnabled", enabled, "expectedVersion", version));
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

    /** A load whose order has a CAD/USD customer set through the API (capturing terms version 1). */
    private static UUID loadWithTerms(UUID org, String setter, String currency) throws SQLException {
        UUID maker = member(org, person("auth0|pol-maker-" + shortId()), "dispatcher");
        UUID load;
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
            s.setString(2, "POL-" + shortId());
            s.setObject(3, maker);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                load = rs.getObject(1, UUID.class);
            }
        }
        UUID customer = UUID.randomUUID();
        admin("INSERT INTO fleetops.customer (id, organization_id, legal_name, billing_currency, created_by_membership, updated_by_membership) "
                + "VALUES (?, ?, ?, ?, ?, ?)", customer, org, "Synthetic Customer " + shortId(), currency, maker, maker);
        UUID order = UUID.fromString(texts("SELECT order_id::text FROM fleetops.freight_load WHERE id = ?::uuid", load.toString()).getFirst());
        as(setter, org).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("customerId", customer.toString())).put("/api/v1/orders/" + order + "/customer").then().statusCode(200);
        return load;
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
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "pol-" + shortId());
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
