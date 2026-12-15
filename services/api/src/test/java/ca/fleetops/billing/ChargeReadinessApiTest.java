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

import ca.fleetops.billing.application.BillingReadiness;
import ca.fleetops.documents.application.DocumentService;
import ca.fleetops.testsupport.PostgresIntegrationTest;
import ca.fleetops.testsupport.QueryCounter;
import ca.fleetops.testsupport.TestIssuer;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;

/**
 * WF-04 A3b (#135; ADR-0023 §4; FIN-02, CR-17, SEC-06): billing readiness from a load's charges, through the HTTP API
 * with real PostgreSQL. Synthetic data only. No load becomes ready here: problems and tax are still unknown.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.context.annotation.Import(QueryCounter.class)
class ChargeReadinessApiTest extends PostgresIntegrationTest {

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
    private UUID membershipB;
    private String accountingA;
    private String accounting2A;
    private String adminA;
    private String dispatcherA;
    private String accountingB;

    @BeforeEach
    void syntheticCarriers() throws SQLException {
        RestAssured.port = port;
        orgA = organization();
        orgB = organization();
        accountingA = "auth0|rdy-acc-" + shortId();
        accounting2A = "auth0|rdy-acc2-" + shortId();
        adminA = "auth0|rdy-admin-" + shortId();
        dispatcherA = "auth0|rdy-disp-" + shortId();
        accountingB = "auth0|rdy-b-" + shortId();
        membershipA = member(orgA, person(accountingA), "accounting");
        member(orgA, person(accounting2A), "accounting");
        member(orgA, person(adminA), "admin");
        member(orgA, person(dispatcherA), "dispatcher");
        membershipB = member(orgB, person(accountingB), "accounting");
    }

    @Test
    void FIN02_aLoadNeedsAnApprovedLineHaulAndNoPendingChargesAndEachBlockerSaysWhoActs() throws SQLException {
        UUID load = deliveredLoadWithTerms(orgA, "CAD", "RDY-1");
        JsonPath none = item(accountingA, orgA, load);
        assertThat(codes(none)).contains("LINE_HAUL_MISSING").doesNotContain("CHARGES_NOT_ENTERED");
        Map<String, Object> lineHaul = check(none, "LINE_HAUL_MISSING");
        assertThat(lineHaul.get("state")).isEqualTo("BLOCKER");
        assertThat(lineHaul.get("responsibleRoles")).isEqualTo(List.of("accounting", "admin", "dispatcher", "owner"));
        assertThat(lineHaul.get("nextActions")).isEqualTo(List.of("propose_charge", "approve_charge"));
        // Nothing to approve yet: approving is offered only for a charge this person may approve (A3b.1).
        assertThat(lineHaul.get("permittedActions")).isEqualTo(List.of("propose_charge"));
        assertThat(check(item(adminA, orgA, load), "LINE_HAUL_MISSING").get("permittedActions")).isEqualTo(List.of("propose_charge"));

        String id = propose(dispatcherA, orgA, load, line("line_haul", "2800.00", "CAD", null)).then().statusCode(201).extract().path("id");
        JsonPath pending = item(accountingA, orgA, load);
        assertThat(codes(pending)).contains("LINE_HAUL_MISSING", "CHARGES_PENDING");
        Map<String, Object> waiting = check(pending, "CHARGES_PENDING");
        assertThat(waiting.get("chargeIds")).isEqualTo(List.of(id));
        assertThat(waiting.get("responsibleRoles")).isEqualTo(List.of("accounting", "admin", "dispatcher", "owner"));
        // Accounting may approve or reject the dispatcher's charge, but not withdraw it: only its proposer can.
        assertThat(waiting.get("permittedActions")).isEqualTo(List.of("approve_charge", "reject_charge"));
        assertThat(check(pending, "LINE_HAUL_MISSING").get("permittedActions")).isEqualTo(List.of("propose_charge", "approve_charge"));
        assertThat(check(pending, "LINE_HAUL_MISSING").get("chargeIds")).isEqualTo(List.of(id));
        assertThat(check(item(adminA, orgA, load), "CHARGES_PENDING").get("permittedActions")).isEqualTo(List.of());
        assertThat(pending.getList("amounts.pending")).containsExactly("2800.00");

        decide(accountingA, orgA, load, id, "approve", Map.of("expectedVersion", 1)).then().statusCode(200);
        JsonPath approved = item(accountingA, orgA, load);
        assertThat(codes(approved)).contains("CHARGES_APPROVED").doesNotContain("LINE_HAUL_MISSING", "CHARGES_PENDING");
        assertThat(check(approved, "CHARGES_APPROVED").get("state")).isEqualTo("MET");
        assertThat(approved.getList("amounts.currency")).containsExactly("CAD");
        assertThat(approved.getList("amounts.approved")).containsExactly("2800.00");
        // Problems and tax are still unknown, so the load is still not ready.
        assertThat(approved.getBoolean("ready")).isFalse();
        assertThat(approved.getList("checks.state")).contains("UNKNOWN");
    }

    @Test
    void SEC07_chargeAndFinancialDocumentReadsAnswerEveryRoleExactlyAsBefore() throws SQLException {
        // ADR-0028 step 1: the reads moved to charges.read and documents.financial.read, granted as before.
        UUID load = deliveredLoadWithTerms(orgA, "CAD", "FV-1");
        String id = propose(dispatcherA, orgA, load, line("line_haul", "2100.00", "CAD", null)).then().statusCode(201).extract().path("id");
        storedDocument(orgA, load, "rate_confirmation", membershipA);
        String managerA = "auth0|fv-mgr-" + shortId();
        String supportA = "auth0|fv-sup-" + shortId();
        member(orgA, person(managerA), "manager");
        member(orgA, person(supportA), "support");

        // Charges: the proposers' roles read them (the dispatcher too, as before); manager and support don't.
        for (String reader : List.of(accountingA, adminA, dispatcherA)) {
            given().auth().oauth2(ISSUER.accessToken(reader)).header(HEADER, orgA.toString())
                    .get("/api/v1/loads/" + load + "/charges").then().statusCode(200);
            given().auth().oauth2(ISSUER.accessToken(reader)).header(HEADER, orgA.toString())
                    .get("/api/v1/loads/" + load + "/charges/" + id).then().statusCode(200);
        }
        for (String other : List.of(managerA, supportA)) {
            given().auth().oauth2(ISSUER.accessToken(other)).header(HEADER, orgA.toString())
                    .get("/api/v1/loads/" + load + "/charges").then().statusCode(403);
        }
        // Financial documents: every role that sees the board still sees the rate confirmation's file name.
        for (String viewer : List.of(accountingA, adminA, dispatcherA, managerA, supportA)) {
            JsonPath docs = given().auth().oauth2(ISSUER.accessToken(viewer)).header(HEADER, orgA.toString())
                    .get("/api/v1/loads/" + load + "/documents").then().statusCode(200).extract().jsonPath();
            assertThat(docs.getList("documentType", String.class)).contains("rate_confirmation");
            assertThat(docs.getList("fileName", String.class)).contains("synthetic.pdf");
        }
        // Another organization still gets nothing.
        given().auth().oauth2(ISSUER.accessToken(accountingB)).header(HEADER, orgB.toString())
                .get("/api/v1/loads/" + load + "/charges").then().statusCode(404);
    }

    @Test
    void FIN02_rejectedWithdrawnAndVoidedChargesAreLeftOutOfReadinessAndTotals() throws SQLException {
        UUID load = deliveredLoadWithTerms(orgA, "CAD", "RDY-2");
        String kept = propose(dispatcherA, orgA, load, line("line_haul", "1900.00", "CAD", null)).then().statusCode(201).extract().path("id");
        decide(accountingA, orgA, load, kept, "approve", Map.of("expectedVersion", 1)).then().statusCode(200);
        String rejected = propose(dispatcherA, orgA, load, line("toll", "12.40", "CAD", "R-1")).then().statusCode(201).extract().path("id");
        decide(accountingA, orgA, load, rejected, "reject", Map.of("expectedVersion", 1, "reason", "wrong_amount")).then().statusCode(200);
        String withdrawn = propose(dispatcherA, orgA, load, line("toll", "8.00", "CAD", "R-2")).then().statusCode(201).extract().path("id");
        decide(dispatcherA, orgA, load, withdrawn, "withdraw", Map.of("expectedVersion", 1)).then().statusCode(200);
        String voided = propose(dispatcherA, orgA, load, line("toll", "5.00", "CAD", "R-3")).then().statusCode(201).extract().path("id");
        decide(accountingA, orgA, load, voided, "approve", Map.of("expectedVersion", 1)).then().statusCode(200);
        decide(accountingA, orgA, load, voided, "void", Map.of("expectedVersion", 2, "reason", "Receipt cancelled")).then().statusCode(200);

        JsonPath item = item(accountingA, orgA, load);
        assertThat(codes(item)).contains("CHARGES_APPROVED").doesNotContain("CHARGES_PENDING", "CURRENCY_MISMATCH", "CHARGE_EVIDENCE_MISSING");
        assertThat(item.getList("amounts.approved")).containsExactly("1900.00");
        assertThat(item.getList("amounts.pending")).containsExactly("0.00");
    }

    @Test
    void FIN02_chargeReadsListTheActionsEachPersonMayTakeAsTheCommandsDecide() throws SQLException {
        // G-7: the existing charge list and detail carry per-charge permittedActions from the commands' own rule.
        UUID load = deliveredLoadWithTerms(orgA, "CAD", "G7-1");
        String haul = propose(dispatcherA, orgA, load, line("line_haul", "2400.00", "CAD", null)).then().statusCode(201).extract().path("id");

        assertThat(chargeActions(dispatcherA, load, haul)).containsExactly("update_charge", "withdraw_charge");
        assertThat(chargeActions(accountingA, load, haul)).containsExactly("update_charge", "approve_charge", "reject_charge");
        // Admin may change a proposed charge, but not withdraw someone else's or approve.
        assertThat(chargeActions(adminA, load, haul)).containsExactly("update_charge");
        JsonPath detail = given().auth().oauth2(ISSUER.accessToken(accountingA)).header(HEADER, orgA.toString())
                .get("/api/v1/loads/" + load + "/charges/" + haul).then().statusCode(200).extract().jsonPath();
        assertThat(detail.getList("charge.permittedActions", String.class)).containsExactly("update_charge", "approve_charge", "reject_charge");
        assertThat(detail.getBoolean("charge.selfApproval")).isFalse();

        // What the reads leave out, the commands refuse.
        decide(dispatcherA, orgA, load, haul, "approve", Map.of("expectedVersion", 1)).then().statusCode(403);
        decide(adminA, orgA, load, haul, "withdraw", Map.of("expectedVersion", 1)).then().statusCode(403);
        // What they offer, the commands accept.
        decide(accountingA, orgA, load, haul, "approve", Map.of("expectedVersion", 1)).then().statusCode(200);
        assertThat(chargeActions(accountingA, load, haul)).containsExactly("void_charge");
        assertThat(chargeActions(dispatcherA, load, haul)).isEmpty();
        assertThat(chargeActions(adminA, load, haul)).isEmpty();

        // Separation of duties: accounting can't approve its own charge (no sole-approver exception); a colleague can.
        // Rejecting one's own proposal is allowed by the charge rule today (it ends the charge), so it is offered.
        String toll = propose(accountingA, orgA, load, line("toll", "14.20", "CAD", "G7-T")).then().statusCode(201).extract().path("id");
        assertThat(chargeActions(accountingA, load, toll)).containsExactly("update_charge", "withdraw_charge", "reject_charge");
        assertThat(chargeActions(accounting2A, load, toll)).containsExactly("update_charge", "approve_charge", "reject_charge");
        decide(accountingA, orgA, load, toll, "approve", Map.of("expectedVersion", 1)).then().statusCode(409);
        decide(accounting2A, orgA, load, toll, "approve", Map.of("expectedVersion", 1)).then().statusCode(200);

        // Totals are unchanged by the new fields; another organization still gets nothing.
        JsonPath list = given().auth().oauth2(ISSUER.accessToken(accountingA)).header(HEADER, orgA.toString())
                .get("/api/v1/loads/" + load + "/charges").then().statusCode(200).extract().jsonPath();
        assertThat(list.getList("totals.approved", String.class)).containsExactly("2414.20");
        given().auth().oauth2(ISSUER.accessToken(accountingB)).header(HEADER, orgB.toString())
                .get("/api/v1/loads/" + load + "/charges/" + haul).then().statusCode(404);
    }

    /** The permittedActions the charge list gives this person (in organization A) for one charge. */
    @SuppressWarnings("unchecked")
    private List<String> chargeActions(String subject, UUID load, String chargeId) {
        List<Map<String, Object>> items = given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, orgA.toString())
                .get("/api/v1/loads/" + load + "/charges").then().statusCode(200).extract().jsonPath().getList("items");
        return (List<String>) items.stream().filter(i -> chargeId.equals(i.get("id"))).findFirst().orElseThrow().get("permittedActions");
    }

    @Test
    void CR17_aChargeInAnotherCurrencyThanTheOrderTermsBlocksAndCurrenciesAreNeverAdded() throws SQLException {
        UUID cad = deliveredLoadWithTerms(orgA, "CAD", "RDY-3");
        String haul = propose(dispatcherA, orgA, cad, line("line_haul", "2800.00", "CAD", null)).then().statusCode(201).extract().path("id");
        decide(accountingA, orgA, cad, haul, "approve", Map.of("expectedVersion", 1)).then().statusCode(200);
        UUID usd = deliveredLoadWithTerms(orgA, "USD", "RDY-4");
        String usdHaul = propose(dispatcherA, orgA, usd, line("line_haul", "3500.00", "USD", null)).then().statusCode(201).extract().path("id");
        decide(accountingA, orgA, usd, usdHaul, "approve", Map.of("expectedVersion", 1)).then().statusCode(200);
        JsonPath page = given().auth().oauth2(ISSUER.accessToken(accountingA)).header(HEADER, orgA.toString())
                .get("/api/v1/billing/readiness").jsonPath();
        assertThat(page.getList("amounts.currency")).containsExactly("CAD", "USD");
        assertThat(page.getList("amounts.approved")).containsExactly("2800.00", "3500.00");

        // The CAD order's terms move to USD (an amendment with a reason): the approved CAD line haul no longer fits.
        UUID order = orderOfLoad(cad);
        UUID customer = UUID.fromString(texts("SELECT customer_id::text FROM fleetops.order_customer WHERE order_id = ?::uuid",
                order.toString()).getFirst());
        admin("UPDATE fleetops.customer SET billing_currency = 'USD', version = version + 1 WHERE id = ?", customer);
        amendTerms(accountingA, orgA, order).then().statusCode(201);
        JsonPath moved = item(accountingA, orgA, cad);
        assertThat(moved.getString("billingCurrency")).isEqualTo("USD");
        assertThat(codes(moved)).contains("CURRENCY_MISMATCH", "LINE_HAUL_MISSING");
        assertThat(check(moved, "CURRENCY_MISMATCH").get("chargeIds")).isEqualTo(List.of(haul));
        // An approved charge can only be voided (withdraw and reject need a proposed charge).
        assertThat(check(moved, "CURRENCY_MISMATCH").get("permittedActions")).isEqualTo(List.of("void_charge", "propose_charge"));
        assertThat(charges(moved, "CURRENCY_MISMATCH")).singleElement().satisfies(c -> {
            assertThat(c.get("chargeId")).isEqualTo(haul);
            assertThat(c.get("status")).isEqualTo("approved");
            assertThat(c.get("version")).isEqualTo(2);
            assertThat(c.get("permittedActions")).isEqualTo(List.of("void_charge"));
        });
    }

    @Test
    void FIN02_aChargeTypeThatNeedsEvidenceBlocksUntilItHasEvidence() throws SQLException {
        UUID load = deliveredLoadWithTerms(orgA, "CAD", "RDY-5");
        String lumper = propose(dispatcherA, orgA, load, line("lumper", "120.00", "CAD", "L-1")).then().statusCode(201).extract().path("id");
        JsonPath item = item(accountingA, orgA, load);
        assertThat(codes(item)).contains("CHARGE_EVIDENCE_MISSING", "CHARGES_PENDING");
        assertThat(check(item, "CHARGE_EVIDENCE_MISSING").get("chargeIds")).isEqualTo(List.of(lumper));
        // A toll is not on the evidence list (ADR-0023 §3; carrier validation pending), so it doesn't add the blocker.
        UUID other = deliveredLoadWithTerms(orgA, "CAD", "RDY-6");
        propose(dispatcherA, orgA, other, line("toll", "9.00", "CAD", "T-1")).then().statusCode(201);
        assertThat(codes(item(accountingA, orgA, other))).doesNotContain("CHARGE_EVIDENCE_MISSING");
    }

    @Test
    void FIN02_evidenceMustBeAStoredReceiptOfTheSameLoadAndAPodNeverCounts() throws SQLException {
        UUID load = deliveredLoadWithTerms(orgA, "CAD", "EVD-1");
        UUID elsewhere = deliveredLoadWithTerms(orgA, "CAD", "EVD-2");
        UUID theirs = deliveredLoadWithTermsIn(orgB, accountingB, "CAD", "EVD-B");
        UUID pod = storedDocument(orgA, load, "pod", membershipA);
        UUID bol = storedDocument(orgA, load, "bol", membershipA);
        UUID receipt = storedDocument(orgA, load, "lumper_receipt", membershipA);
        UUID otherLoadsReceipt = storedDocument(orgA, elsewhere, "lumper_receipt", membershipA);
        UUID otherCompanysReceipt = storedDocument(orgB, theirs, "lumper_receipt", membershipB);

        // A POD is never a lumper receipt, and a bill of lading is not a receipt for an "other" charge.
        assertThat(propose(dispatcherA, orgA, load, withDocument(line("lumper", "120.00", "CAD", "L-1"), pod)).then()
                .statusCode(400).extract().<String>path("code")).isEqualTo("evidence-wrong-type");
        Map<String, Object> other = withDocument(line("other", "40.00", "CAD", null), bol);
        other.put("description", "Pallet exchange");
        assertThat(propose(dispatcherA, orgA, load, other).then().statusCode(400).extract().<String>path("code"))
                .isEqualTo("evidence-wrong-type");
        // Another load's receipt, or another company's, is not found.
        propose(dispatcherA, orgA, load, withDocument(line("lumper", "120.00", "CAD", "L-2"), otherLoadsReceipt)).then().statusCode(404);
        propose(dispatcherA, orgA, load, withDocument(line("lumper", "120.00", "CAD", "L-3"), otherCompanysReceipt)).then().statusCode(404);
        propose(dispatcherA, orgA, load, withDocument(line("lumper", "120.00", "CAD", "L-4"), UUID.randomUUID())).then().statusCode(404);
        assertThat(texts("SELECT id::text FROM fleetops.charge WHERE load_id = ?::uuid", load.toString())).isEmpty();

        // The lumper receipt of this load counts: no evidence blocker.
        String lumper = propose(dispatcherA, orgA, load, withDocument(line("lumper", "120.00", "CAD", "L-5"), receipt)).then()
                .statusCode(201).extract().path("id");
        JsonPath item = item(accountingA, orgA, load);
        assertThat(codes(item)).doesNotContain("CHARGE_EVIDENCE_MISSING");
        assertThat(check(item, "CHARGES_PENDING").get("chargeIds")).isEqualTo(List.of(lumper));
        // A non-evidence type may point to any document of the load (here the POD): it is not a blocker.
        propose(dispatcherA, orgA, load, withDocument(line("detention", "75.00", "CAD", "D-1"), pod)).then().statusCode(201);
        assertThat(codes(item(accountingA, orgA, load))).doesNotContain("CHARGE_EVIDENCE_MISSING");
    }

    @Test
    void FIN02_readinessChecksTheDocumentTypeNotJustThatAnIdIsThere() {
        UUID load = UUID.randomUUID();
        UUID pod = UUID.randomUUID();
        UUID receipt = UUID.randomUUID();
        List<DocumentService.Stored> stored = List.of(new DocumentService.Stored(pod, load, "pod", 1),
                new DocumentService.Stored(receipt, load, "lumper_receipt", 1));
        // An older charge saved with a POD as its evidence still shows the blocker.
        assertThat(BillingReadiness.evidenceVerified("lumper", pod, stored)).isFalse();
        assertThat(BillingReadiness.evidenceVerified("lumper", null, stored)).isFalse();
        assertThat(BillingReadiness.evidenceVerified("lumper", UUID.randomUUID(), stored)).isFalse();
        assertThat(BillingReadiness.evidenceVerified("lumper", receipt, stored)).isTrue();
        assertThat(BillingReadiness.evidenceVerified("other", receipt, stored)).isFalse();
    }

    @Test
    void FIN04_permittedActionsArePerChargeAndMatchWhatTheCommandsAccept() throws SQLException {
        UUID load = deliveredLoadWithTerms(orgA, "CAD", "ACT-1");
        String id = propose(accountingA, orgA, load, line("line_haul", "2600.00", "CAD", null)).then().statusCode(201).extract().path("id");

        // The proposer may withdraw or reject it but not approve it (the sole-approver exception is off and there are two approvers).
        Map<String, Object> mine = charges(item(accountingA, orgA, load), "CHARGES_PENDING").getFirst();
        assertThat(mine.get("chargeId")).isEqualTo(id);
        assertThat(mine.get("version")).isEqualTo(1);
        assertThat(mine.get("permittedActions")).isEqualTo(List.of("reject_charge", "withdraw_charge"));
        assertThat(decide(accountingA, orgA, load, id, "approve", Map.of("expectedVersion", 1)).then().statusCode(409)
                .extract().<String>path("code")).isEqualTo("independent-approval-required");
        assertThat(decide(accountingA, orgA, load, id, "approve", Map.of("expectedVersion", 1, "selfApprovalReason", "Me")).then()
                .statusCode(409).extract().<String>path("code")).isEqualTo("self-approval-not-allowed");

        // Another approver may approve or reject it, but not withdraw someone else's charge.
        Map<String, Object> theirs = charges(item(accounting2A, orgA, load), "CHARGES_PENDING").getFirst();
        assertThat(theirs.get("permittedActions")).isEqualTo(List.of("approve_charge", "reject_charge"));
        assertThat(theirs.get("selfApproval")).isEqualTo(false);
        decide(accounting2A, orgA, load, id, "withdraw", Map.of("expectedVersion", 1)).then().statusCode(403);

        // The proposer edits it: version 2. An approval sent with version 1 is stale; readiness shows version 2.
        Map<String, Object> edited = line("line_haul", "2650.00", "CAD", null);
        edited.put("expectedVersion", 1);
        given().auth().oauth2(ISSUER.accessToken(accountingA)).header(HEADER, orgA.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON).body(edited)
                .put("/api/v1/loads/" + load + "/charges/" + id).then().statusCode(200);
        assertThat(decide(accounting2A, orgA, load, id, "approve", Map.of("expectedVersion", 1)).then().statusCode(409)
                .extract().<String>path("code")).isEqualTo("stale-version");
        assertThat(charges(item(accounting2A, orgA, load), "CHARGES_PENDING").getFirst().get("version")).isEqualTo(2);
        decide(accounting2A, orgA, load, id, "approve", Map.of("expectedVersion", 2)).then().statusCode(200);

        // Approved: it can't be approved, rejected or withdrawn again.
        for (String action : List.of("approve", "reject", "withdraw")) {
            Map<String, Object> body = new HashMap<>(Map.of("expectedVersion", 3));
            if (action.equals("reject")) {
                body.put("reason", "wrong_amount");
            }
            assertThat(decide(action.equals("withdraw") ? accountingA : accounting2A, orgA, load, id, action, body).then()
                    .statusCode(409).extract().<String>path("code")).as(action).isEqualTo("invalid-transition");
        }
    }

    @Test
    void FIN04_aSoleApproverIsOfferedSelfApprovalOnlyWhileTheExceptionIsOn() throws SQLException {
        UUID small = organization();
        String owner = "auth0|rdy-sole-" + shortId();
        member(small, person(owner), "owner");
        UUID load = deliveredLoadWithTermsIn(small, owner, "CAD", "SOLE-1");
        String id = propose(owner, small, load, line("line_haul", "2100.00", "CAD", null)).then().statusCode(201).extract().path("id");
        assertThat(charges(item(owner, small, load), "CHARGES_PENDING").getFirst().get("permittedActions"))
                .isEqualTo(List.of("reject_charge", "withdraw_charge"));

        given().auth().oauth2(ISSUER.accessToken(owner)).header(HEADER, small.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("selfApprovalEnabled", true, "reason", "I run dispatch and accounting alone", "expectedVersion", 0))
                .put("/api/v1/billing/policy").then().statusCode(200);
        Map<String, Object> now = charges(item(owner, small, load), "CHARGES_PENDING").getFirst();
        assertThat(now.get("permittedActions")).isEqualTo(List.of("approve_charge", "reject_charge", "withdraw_charge"));
        assertThat(now.get("selfApproval")).isEqualTo(true);
        decide(owner, small, load, id, "approve", Map.of("expectedVersion", 1, "selfApprovalReason", "Checked the rate confirmation"))
                .then().statusCode(200);
    }

    @Test
    void FIN02_anOpenProblemThatHoldsBillingBlocksAndSaysWhoIsResponsible() throws SQLException {
        UUID load = deliveredLoadWithTerms(orgA, "CAD", "HOLD-1");
        assertThat(check(item(accountingA, orgA, load), "NO_BILLING_HOLDS").get("state")).isEqualTo("MET");
        String hold = problem(accountingA, orgA, load, "rate_dispute", "hold").then().statusCode(201).extract().path("problemId");
        String info = problem(accountingA, orgA, load, "delay", "none").then().statusCode(201).extract().path("problemId");

        JsonPath item = item(accountingA, orgA, load);
        assertThat(codes(item)).contains("BILLING_HOLD", "PROBLEMS_OPEN").doesNotContain("NO_BILLING_HOLDS", "PROBLEMS_NOT_TRACKED");
        Map<String, Object> blocked = check(item, "BILLING_HOLD");
        assertThat(blocked.get("state")).isEqualTo("BLOCKER");
        assertThat(blocked.get("details")).isEqualTo(List.of(hold));
        assertThat(blocked.get("nextActions")).isEqualTo(List.of("resolve_problem", "cancel_problem", "release_hold"));
        // Accounting may resolve or cancel; releasing the hold is for an owner or a manager (FIN-02 override).
        assertThat(blocked.get("permittedActions")).isEqualTo(List.of("resolve_problem", "cancel_problem"));
        assertThat(blocked.get("responsibleRoles")).isEqualTo(List.of("accounting", "admin", "dispatcher", "manager", "owner", "support"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> named = (List<Map<String, Object>>) blocked.get("problems");
        assertThat(named).singleElement().satisfies(p -> {
            assertThat(p.get("problemId")).isEqualTo(hold);
            assertThat(p.get("type")).isEqualTo("rate_dispute");
            assertThat(p.get("responsibleMembershipId")).isEqualTo(membershipA.toString());
            assertThat(p.get("status")).isEqualTo("open");
            assertThat(p.get("permittedActions")).isEqualTo(List.of("resolve_problem", "cancel_problem"));
        });
        assertThat(check(item, "PROBLEMS_OPEN").get("state")).isEqualTo("INFO");
        assertThat(check(item, "PROBLEMS_OPEN").get("details")).isEqualTo(List.of(info));

        given().auth().oauth2(ISSUER.accessToken(accountingA)).header(HEADER, orgA.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("expectedVersion", 1, "text", "Customer paid the confirmed rate"))
                .post("/api/v1/loads/" + load + "/problems/" + hold + "/resolve").then().statusCode(200);
        // A4.1 (#145): resolving the problem does not end the hold. Billing waits for a financial release.
        JsonPath resolved = item(accountingA, orgA, load);
        assertThat(codes(resolved)).contains("BILLING_HOLD", "PROBLEMS_OPEN").doesNotContain("NO_BILLING_HOLDS");
        Map<String, Object> stillHeld = check(resolved, "BILLING_HOLD");
        assertThat(stillHeld.get("permittedActions")).isEqualTo(List.of());
        @SuppressWarnings("unchecked")
        Map<String, Object> waiting = ((List<Map<String, Object>>) stillHeld.get("problems")).getFirst();
        assertThat(waiting.get("status")).isEqualTo("resolved");
        assertThat(waiting.get("permittedActions")).isEqualTo(List.of());

        String owner = "auth0|rdy-owner-" + shortId();
        member(orgA, person(owner), "owner");
        assertThat(check(item(owner, orgA, load), "BILLING_HOLD").get("permittedActions")).isEqualTo(List.of("release_hold"));
        given().auth().oauth2(ISSUER.accessToken(owner)).header(HEADER, orgA.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("expectedVersion", 2, "text", "Paid in full; release for billing"))
                .post("/api/v1/loads/" + load + "/problems/" + hold + "/release-hold").then().statusCode(200);
        JsonPath after = item(accountingA, orgA, load);
        assertThat(codes(after)).contains("NO_BILLING_HOLDS", "PROBLEMS_OPEN").doesNotContain("BILLING_HOLD");
    }

    @Test
    void DOC05_requiredDocumentsAreCheckedAgainstStoredDocumentsOfTheLoad() throws SQLException {
        UUID load = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "DOCS-1", "pod", "bol", "rate_confirmation", "lumper_receipt");
        UUID elsewhere = deliveredLoadWithTerms(orgA, "CAD", "DOCS-2");
        // A BOL on another load, and another company's lumper receipt, don't count for this load.
        storedDocument(orgA, elsewhere, "bol", membershipA);
        storedDocument(orgB, deliveredLoadWithTermsIn(orgB, accountingB, "CAD", "DOCS-B"), "lumper_receipt", membershipB);

        JsonPath item = item(accountingA, orgA, load);
        assertThat(codes(item)).doesNotContain("REQUIRED_DOCUMENT_NOT_VERIFIABLE", "REQUIRED_DOCUMENT_RECEIVED");
        List<Map<String, Object>> missing = checks(item, "REQUIRED_DOCUMENT_MISSING");
        assertThat(missing).extracting(m -> m.get("details")).containsExactly(List.of("bol"), List.of("rate_confirmation"),
                List.of("lumper_receipt"));
        assertThat(missing).allSatisfy(m -> assertThat(m.get("state")).isEqualTo("BLOCKER"));
        // Document-specific next steps: a BOL comes from dispatch; a lumper receipt can also come from accounting.
        assertThat(missing.get(0).get("nextActions")).isEqualTo(List.of("upload_document"));
        assertThat(missing.get(0).get("permittedActions")).isEqualTo(List.of());
        // Rate confirmations and receipts can come from accounting too (#152).
        for (Map<String, Object> financial : List.of(missing.get(1), missing.get(2))) {
            assertThat(financial.get("nextActions")).isEqualTo(List.of("upload_document", "upload_receipt"));
            assertThat(financial.get("permittedActions")).isEqualTo(List.of("upload_receipt"));
            assertThat(financial.get("responsibleRoles")).isEqualTo(List.of("accounting", "admin", "dispatcher", "owner"));
        }

        storedDocument(orgA, load, "bol", membershipA);
        storedDocument(orgA, load, "rate_confirmation", membershipA);
        storedDocument(orgA, load, "lumper_receipt", membershipA);
        storedDocument(orgA, load, "lumper_receipt", membershipA);
        JsonPath after = item(accountingA, orgA, load);
        assertThat(codes(after)).doesNotContain("REQUIRED_DOCUMENT_MISSING");
        assertThat(checks(after, "REQUIRED_DOCUMENT_RECEIVED")).extracting(m -> m.get("details"))
                .containsExactly(List.of("bol", "1"), List.of("rate_confirmation", "1"),
                List.of("lumper_receipt", "2"));
        // Storing a rate confirmation never changes the order's agreed terms.
        assertThat(after.getInt("termsVersion")).isEqualTo(1);
        assertThat(checks(after, "REQUIRED_DOCUMENT_RECEIVED")).allSatisfy(m -> assertThat(m.get("state")).isEqualTo("MET"));
    }

    @Test
    void FIN02_actionRequiredListsEachBlockerOnceWithPriorityAgeAmountsAndActions() throws SQLException {
        UUID cad = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "ACT-CAD", "pod", "bol");
        UUID usd = deliveredLoadWithTermsIn(orgA, accountingA, "USD", "ACT-USD", "pod");
        UUID moving = plannedLoad(orgA, "ACT-MOVING");
        String haul = propose(dispatcherA, orgA, cad, line("line_haul", "2600.00", "CAD", null)).then().statusCode(201).extract().path("id");
        propose(dispatcherA, orgA, usd, line("line_haul", "1000.00", "USD", null)).then().statusCode(201);
        String hold = problem(accountingA, orgA, cad, "rate_dispute", "hold").then().statusCode(201).extract().path("problemId");
        String breakdown = problem(accountingA, orgA, moving, "breakdown", "none").then().statusCode(201).extract().path("problemId");

        JsonPath page = work(accountingA, orgA, "").then().statusCode(200).extract().jsonPath();
        List<String> ids = page.getList("items.id");
        assertThat(ids).doesNotHaveDuplicates().contains("PROBLEM:" + hold, "PROBLEM:" + breakdown, "POD_MISSING:" + cad,
                "REQUIRED_DOCUMENT_MISSING:" + cad + ":bol", "CHARGES_PENDING:" + cad, "LINE_HAUL_MISSING:" + cad, "POD_MISSING:" + usd);
        // The hold is listed once, as a problem (readiness also reports it; not counted twice). Tax (unknown) isn't listed.
        assertThat(page.getList("items.code", String.class)).containsOnlyOnce("BILLING_HOLD")
                .doesNotContain("NO_BILLING_HOLDS", "PROBLEMS_OPEN", "FINANCIAL_INFORMATION_INCOMPLETE");
        assertThat(page.getString("items[0].id")).isEqualTo("PROBLEM:" + hold);
        assertThat(page.getString("items[0].priority")).isEqualTo("critical");
        assertThat(page.getList("items.priority", String.class)).isSortedAccordingTo(
                java.util.Comparator.comparingInt(p -> List.of("critical", "high", "normal").indexOf(p)));
        assertThat(page.getString("items[0].assignedMembershipId")).isEqualTo(membershipA.toString());
        assertThat(page.getString("items[0].references.problemId")).isEqualTo(hold);
        // A problem on a load that isn't delivered yet is listed too, with its load reference.
        Map<String, Object> moved = item(page, "PROBLEM:" + breakdown);
        assertThat(moved.get("loadReference")).isEqualTo("ACT-MOVING");
        assertThat(moved.get("permittedActions")).isEqualTo(List.of("resolve_problem", "cancel_problem"));
        // Charges: the affected amounts per currency; actions for this caller; references to the charges.
        Map<String, Object> pending = item(page, "CHARGES_PENDING:" + cad);
        assertThat(pending.get("amounts")).isEqualTo(List.of(Map.of("currency", "CAD", "approved", "0.00", "pending", "2600.00")));
        assertThat(pending.get("permittedActions")).isEqualTo(List.of("approve_charge", "reject_charge"));
        assertThat(((Map<?, ?>) pending.get("references")).get("chargeIds")).isEqualTo(List.of(haul));
        // Age (#159): the charge was proposed just now, so the blocker is new even though the load was delivered on 1 Dec.
        assertThat(pending.get("blockerSinceSource")).isEqualTo("charge_proposed");
        assertThat(pending.get("ageBasis")).isEqualTo("blocker");
        assertThat(((Number) pending.get("ageHours")).longValue()).isZero();
        assertThat(pending.get("deliveredAt")).isNotNull();
        Map<String, Object> pod = item(page, "POD_MISSING:" + cad);
        assertThat(pod.get("blockerSince")).isNull();
        assertThat(pod.get("ageBasis")).isEqualTo("delivery");
        assertThat(((Number) pod.get("ageHours")).longValue()).isGreaterThan(24);
        // Blocked totals: each load once, CAD and USD kept apart.
        assertThat(page.getList("blocked")).containsExactly(Map.of("currency", "CAD", "approved", "0.00", "pending", "2600.00"),
                Map.of("currency", "USD", "approved", "0.00", "pending", "1000.00"));
        assertThat(page.getInt("total")).isEqualTo(ids.size());
        assertThat(page.getInt("counts.POD_MISSING")).isEqualTo(2);
        assertThat(page.getBoolean("financialDetails")).isTrue();

        // Server-side filters, sorting and paging.
        assertThat(work(accountingA, orgA, "?kind=document").then().statusCode(200).extract().jsonPath().getList("items.code", String.class))
                .containsOnly("POD_MISSING", "REQUIRED_DOCUMENT_MISSING");
        assertThat(work(accountingA, orgA, "?code=CHARGES_PENDING,LINE_HAUL_MISSING&loadId=" + usd).then().statusCode(200).extract()
                .jsonPath().getList("items.id", String.class)).containsExactlyInAnyOrder("CHARGES_PENDING:" + usd, "LINE_HAUL_MISSING:" + usd);
        // The currency filter selects loads (#159): every item of the USD load, documents included; totals in USD only.
        JsonPath inUsd = work(accountingA, orgA, "?currency=USD").then().statusCode(200).extract().jsonPath();
        assertThat(inUsd.getList("items.id", String.class)).containsExactlyInAnyOrder("POD_MISSING:" + usd, "CHARGES_PENDING:" + usd,
                "LINE_HAUL_MISSING:" + usd, "BILLING_PROFILE_INCOMPLETE:" + usd);
        assertThat(inUsd.getList("blocked")).containsExactly(Map.of("currency", "USD", "approved", "0.00", "pending", "1000.00"));
        // Both problems were opened as critical; the older one comes first.
        assertThat(work(accountingA, orgA, "?priority=critical").then().statusCode(200).extract().jsonPath().getList("items.id", String.class))
                .containsExactly("PROBLEM:" + hold, "PROBLEM:" + breakdown);
        JsonPath first = work(accountingA, orgA, "?sort=load&size=2").then().statusCode(200).extract().jsonPath();
        JsonPath second = work(accountingA, orgA, "?sort=load&size=2&page=1").then().statusCode(200).extract().jsonPath();
        assertThat(first.getList("items.loadReference", String.class)).containsExactly("ACT-CAD", "ACT-CAD");
        assertThat(first.getInt("total")).isEqualTo(ids.size());
        assertThat(second.getList("items.id", String.class)).doesNotContainAnyElementsOf(first.getList("items.id", String.class));
        assertThat(work(accountingA, orgA, "").then().extract().jsonPath().getList("items.id")).isEqualTo(ids); // deterministic
        assertThat(work(accountingA, orgA, "?kind=urgent").then().statusCode(400).extract().<String>path("code")).isEqualTo("invalid-filter");
        assertThat(work(accountingA, orgA, "?size=201").then().statusCode(400).extract().<String>path("code")).isEqualTo("invalid-page");
    }

    @Test
    void FIN02_withoutBillingAccessOnlyOperationalItemsAndNoAmounts() throws SQLException {
        UUID load = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "OPS-1", "pod", "bol");
        propose(dispatcherA, orgA, load, line("line_haul", "2600.00", "CAD", null)).then().statusCode(201);
        String hold = problem(accountingA, orgA, load, "damaged_freight", "hold").then().statusCode(201).extract().path("problemId");
        JsonPath page = work(dispatcherA, orgA, "").then().statusCode(200).extract().jsonPath();
        assertThat(page.getList("items.code", String.class)).containsExactlyInAnyOrder("BILLING_HOLD", "POD_MISSING",
                "REQUIRED_DOCUMENT_MISSING");
        assertThat(page.getList("items.amounts")).containsOnlyNulls();
        assertThat(page.getList("blocked")).isNull();
        assertThat(page.getBoolean("financialDetails")).isFalse();
        // The dispatcher may upload the documents; they can't release the hold.
        assertThat(item(page, "POD_MISSING:" + load).get("permittedActions")).isEqualTo(List.of("upload_pod"));
        assertThat(item(page, "PROBLEM:" + hold).get("permittedActions")).isEqualTo(List.of("resolve_problem", "cancel_problem"));
        // A driver can't see the list.
        String driver = "auth0|act-drv-" + shortId();
        member(orgA, person(driver), "driver");
        work(driver, orgA, "").then().statusCode(403);
    }

    @Test
    void SEC06_actionRequiredShowsOnlyTheCallersOrganization() throws SQLException {
        UUID theirs = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "ISO-A");
        problem(accountingA, orgA, theirs, "delay", "hold").then().statusCode(201);
        JsonPath b = work(accountingB, orgB, "").then().statusCode(200).extract().jsonPath();
        assertThat(b.getList("items.loadId", String.class)).doesNotContain(theirs.toString());
        assertThat(b.getInt("total")).isZero();
        work(accountingB, orgB, "?loadId=" + theirs).then().statusCode(200).body("total", org.hamcrest.Matchers.equalTo(0));
    }

    @Test
    void DSP08_searchFindsByLoadReferenceCustomerAndBlocker() throws SQLException {
        UUID alpha = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "SRCH-ALPHA-1");
        UUID beta = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "SRCH-BETA-2");
        String customer = customerOf(beta);
        String suffix = customer.substring("Synthetic Customer ".length());

        // Load reference, any case, accents ignored.
        JsonPath byReference = search(accountingA, orgA, "srch-alphá").extract().jsonPath();
        assertThat(byReference.getList("items.loadId", String.class)).isNotEmpty().containsOnly(alpha.toString());
        // Customer name, words in any order; the item carries the name for a caller who may see customers.
        JsonPath byCustomer = search(accountingA, orgA, suffix.toUpperCase(java.util.Locale.ROOT) + " customer").extract().jsonPath();
        assertThat(byCustomer.getList("items.loadId", String.class)).isNotEmpty().containsOnly(beta.toString());
        assertThat(byCustomer.getList("items.customerName", String.class)).containsOnly(customer);
        // Blocker code words.
        JsonPath byBlocker = search(accountingA, orgA, "pod missing").extract().jsonPath();
        assertThat(byBlocker.getList("items.code", String.class)).isNotEmpty().containsOnly("POD_MISSING");
        assertThat(byBlocker.getList("items.loadId", String.class)).contains(alpha.toString(), beta.toString());
    }

    @Test
    void DSP08_searchAppliesBeforePagingAndCounts() throws SQLException {
        for (int n = 1; n <= 3; n++) {
            deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "SRCH-PAGE-" + n);
        }
        deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "OTHER-1");
        JsonPath all = work(accountingA, orgA, "?size=200").then().statusCode(200).extract().jsonPath();
        long expected = all.getList("items.loadReference", String.class).stream().filter(r -> r.startsWith("SRCH-PAGE-")).count();
        assertThat(expected).isGreaterThanOrEqualTo(3);

        JsonPath first = search(accountingA, orgA, "srch-page", "size", "2").extract().jsonPath();
        JsonPath second = search(accountingA, orgA, "srch-page", "size", "2", "page", "1").extract().jsonPath();
        assertThat(first.getLong("total")).isEqualTo(expected);
        assertThat(first.getInt("views.all")).isEqualTo((int) expected);
        assertThat(first.getMap("counts", String.class, Integer.class).values().stream().mapToInt(Integer::intValue).sum())
                .isEqualTo((int) expected);
        assertThat(first.getList("items")).hasSize(2);
        assertThat(second.getList("items.id", String.class)).doesNotContainAnyElementsOf(first.getList("items.id", String.class));
        assertThat(first.getList("items.loadReference", String.class)).allMatch(r -> r.startsWith("SRCH-PAGE-"));
    }

    @Test
    void DSP08_searchNeverMatchesHiddenItemsOrFields() throws SQLException {
        UUID load = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "SRCH-HIDE-1");
        propose(dispatcherA, orgA, load, line("line_haul", "2600.00", "CAD", null)).then().statusCode(201);
        problem(accountingA, orgA, load, "damaged_freight", "hold").then().statusCode(201);
        String supportA = "auth0|srch-sup-" + shortId();
        member(orgA, person(supportA), "support");

        // A billing blocker is found by accounting, never by the dispatcher who can't see billing items.
        assertThat(search(accountingA, orgA, "line haul").extract().jsonPath().getInt("total")).isPositive();
        assertThat(search(dispatcherA, orgA, "line haul").extract().jsonPath().getInt("total")).isZero();
        // Support can't see customers: no customer name on items, and the name finds nothing.
        String suffix = customerOf(load).substring("Synthetic Customer ".length());
        assertThat(search(accountingA, orgA, suffix).extract().jsonPath().getInt("total")).isPositive();
        JsonPath support = search(supportA, orgA, suffix).extract().jsonPath();
        assertThat(support.getInt("total")).isZero();
        assertThat(work(supportA, orgA, "").then().statusCode(200).extract().jsonPath().getList("items.customerName")).containsOnlyNulls();
        // Free text ("Synthetic damaged_freight" in the problem summary) and amounts are never searched.
        assertThat(search(supportA, orgA, "synthetic").extract().jsonPath().getInt("total")).isZero();
        assertThat(search(accountingA, orgA, "2600").extract().jsonPath().getInt("total")).isZero();
        // Another organization finds nothing of this one.
        assertThat(search(accountingB, orgB, "srch-hide").extract().jsonPath().getInt("total")).isZero();
    }

    @Test
    void DSP08_searchRefusesTooShortOrTooLongText() {
        given().auth().oauth2(ISSUER.accessToken(accountingA)).header(HEADER, orgA.toString()).queryParam("q", "a")
                .get("/api/v1/work/action-required").then().statusCode(400);
        given().auth().oauth2(ISSUER.accessToken(accountingA)).header(HEADER, orgA.toString()).queryParam("q", "x".repeat(101))
                .get("/api/v1/work/action-required").then().statusCode(400);
        // Blank means no search.
        given().auth().oauth2(ISSUER.accessToken(accountingA)).header(HEADER, orgA.toString()).queryParam("q", "   ")
                .get("/api/v1/work/action-required").then().statusCode(200);
    }

    /** The action-required list searched for {@code q}, with optional extra parameters as name, value pairs. */
    private static io.restassured.response.ValidatableResponse search(String subject, UUID org, String q, String... more) {
        io.restassured.specification.RequestSpecification request = given().auth().oauth2(ISSUER.accessToken(subject))
                .header(HEADER, org.toString()).queryParam("q", q);
        for (int i = 0; i + 1 < more.length; i += 2) {
            request = request.queryParam(more[i], more[i + 1]);
        }
        return request.get("/api/v1/work/action-required").then().statusCode(200);
    }

    /** The billing customer's legal name of a load's order. */
    private static String customerOf(UUID load) throws SQLException {
        return texts("""
                SELECT c.legal_name FROM fleetops.freight_load l
                JOIN fleetops.order_customer oc ON oc.organization_id = l.organization_id AND oc.order_id = l.order_id
                JOIN fleetops.customer c ON c.organization_id = oc.organization_id AND c.id = oc.customer_id
                WHERE l.id = ?::uuid""", load.toString()).getFirst();
    }

    @Test
    void FIN02_blockedRevenueCountsOnlyLoadsWithAFinancialBlocker() throws SQLException {
        // A delivered CAD load with nothing left to fix: full profile, POD stored, line haul approved.
        UUID clean = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "REV-CLEAN");
        completeProfile(clean);
        storedDocument(orgA, clean, "pod", membershipA);
        String haul = propose(dispatcherA, orgA, clean, line("line_haul", "2600.00", "CAD", null)).then().statusCode(201).extract().path("id");
        decide(accountingA, orgA, clean, haul, "approve", Map.of("expectedVersion", 1)).then().statusCode(200);
        assertThat(work(accountingA, orgA, "").then().extract().jsonPath().getInt("total")).isZero();

        // An open problem with no billing impact is work to do, but it doesn't block revenue.
        String delay = problem(accountingA, orgA, clean, "delay", "none").then().statusCode(201).extract().path("problemId");
        JsonPath onlyProblem = work(accountingA, orgA, "").then().statusCode(200).extract().jsonPath();
        assertThat(onlyProblem.getList("items.id", String.class)).containsExactly("PROBLEM:" + delay);
        assertThat(onlyProblem.getList("blocked")).isEmpty();

        // A USD load with a pending charge and a missing POD: blocked, once, in USD.
        UUID usd = deliveredLoadWithTermsIn(orgA, accountingA, "USD", "REV-USD");
        propose(dispatcherA, orgA, usd, line("line_haul", "900.00", "USD", null)).then().statusCode(201);
        JsonPath mixed = work(accountingA, orgA, "").then().statusCode(200).extract().jsonPath();
        assertThat(mixed.getList("blocked")).containsExactly(Map.of("currency", "USD", "approved", "0.00", "pending", "900.00"));
        // Filtered to the problem only: nothing financial is left in the list, so nothing is blocked.
        assertThat(work(accountingA, orgA, "?code=PROBLEM_OPEN").then().extract().jsonPath().getList("blocked")).isEmpty();
        // Filtered to CAD: only the CAD load's items; its open problem has no hold, so still nothing blocked.
        JsonPath cad = work(accountingA, orgA, "?currency=CAD").then().statusCode(200).extract().jsonPath();
        assertThat(cad.getList("items.id", String.class)).containsExactly("PROBLEM:" + delay);
        assertThat(cad.getList("blocked")).isEmpty();

        // A billing hold is a financial blocker: the CAD load counts once, although it now has two items.
        problem(accountingA, orgA, clean, "rate_dispute", "hold").then().statusCode(201);
        JsonPath held = work(accountingA, orgA, "").then().statusCode(200).extract().jsonPath();
        assertThat(held.getList("blocked")).containsExactly(Map.of("currency", "CAD", "approved", "2600.00", "pending", "0.00"),
                Map.of("currency", "USD", "approved", "0.00", "pending", "900.00"));
        assertThat(work(accountingA, orgA, "?currency=USD").then().extract().jsonPath().getList("blocked"))
                .containsExactly(Map.of("currency", "USD", "approved", "0.00", "pending", "900.00"));
    }

    @Test
    void FIN02_blockerAgeComesFromSourceRecordsAndIsNeverInvented() throws SQLException {
        UUID load = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "AGE-1");
        String id = problem(accountingA, orgA, load, "customer_dispute", "none").then().statusCode(201).extract().path("problemId");
        JsonPath before = work(accountingA, orgA, "").then().statusCode(200).extract().jsonPath();
        Map<String, Object> opened = item(before, "PROBLEM:" + id);
        assertThat(opened.get("blockerSinceSource")).isEqualTo("problem_opened");
        assertThat(opened.get("deliveredAt")).isNotNull();
        // The hold is added later: its age starts when the hold was set, not when the problem was opened.
        given().auth().oauth2(ISSUER.accessToken(accountingA)).header(HEADER, orgA.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("expectedVersion", 1, "priority", "critical", "billingImpact", "hold",
                        "responsibleMembershipId", membershipA.toString(), "summary", "Customer disputes the rate"))
                .put("/api/v1/loads/" + load + "/problems/" + id).then().statusCode(200);
        Map<String, Object> held = item(work(accountingA, orgA, "").then().statusCode(200).extract().jsonPath(), "PROBLEM:" + id);
        assertThat(held.get("blockerSinceSource")).isEqualTo("hold_set");
        assertThat(java.time.Instant.parse((String) held.get("blockerSince")))
                .isAfter(java.time.Instant.parse((String) opened.get("blockerSince")));
        // Missing evidence starts when the charge was saved.
        propose(dispatcherA, orgA, load, line("lumper", "120.00", "CAD", "L-AGE")).then().statusCode(201);
        Map<String, Object> evidence = item(work(accountingA, orgA, "").then().extract().jsonPath(), "CHARGE_EVIDENCE_MISSING:" + load);
        assertThat(evidence.get("blockerSinceSource")).isEqualTo("charge_saved");
        assertThat(evidence.get("ageBasis")).isEqualTo("blocker");
        // No record says when the customer data went missing: no blocker time, age from delivery, said so.
        Map<String, Object> profile = item(work(accountingA, orgA, "").then().extract().jsonPath(), "BILLING_PROFILE_INCOMPLETE:" + load);
        assertThat(profile.get("blockerSince")).isNull();
        assertThat(profile.get("blockerSinceSource")).isNull();
        assertThat(profile.get("ageBasis")).isEqualTo("delivery");
    }

    @Test
    void FIN02_responsibilityIsTheAssignmentThenTheLoadOwnerThenTheRoles() throws SQLException {
        UUID load = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "OWN-1");
        String manager = "auth0|own-mgr-" + shortId();
        String dispatcher = "auth0|own-dsp-" + shortId();
        String dispatcher2 = "auth0|own-dsp2-" + shortId();
        member(orgA, person(manager), "manager");
        UUID dispatcherMember = member(orgA, person(dispatcher), "dispatcher");
        UUID dispatcher2Member = member(orgA, person(dispatcher2), "dispatcher");
        String pod = "POD_MISSING:" + load;
        String profile = "BILLING_PROFILE_INCOMPLETE:" + load;

        Map<String, Object> before = item(work(accountingA, orgA, "").then().extract().jsonPath(), pod);
        assertThat(before.get("responsibleBasis")).isEqualTo("roles");
        assertThat(before.get("responsibleMembershipId")).isNull();
        assertThat(before.get("assignmentVersion")).isEqualTo(0);

        // The dispatcher names themself as the load's default owner: it covers every item of the load they can act on.
        ownership(dispatcher, orgA, "PUT", "/api/v1/loads/" + load + "/owner", Map.of("expectedVersion", 0, "ownerMembershipId",
                dispatcherMember.toString())).then().statusCode(200).body("version", org.hamcrest.Matchers.equalTo(1));
        JsonPath owned = work(accountingA, orgA, "").then().extract().jsonPath();
        assertThat(item(owned, pod).get("responsibleBasis")).isEqualTo("load_owner");
        assertThat(item(owned, pod).get("responsibleMembershipId")).isEqualTo(dispatcherMember.toString());
        assertThat(item(owned, pod).get("namedPersonCannotAct")).isEqualTo(false);
        // A dispatcher can't fix the customer's billing details: that item stays with the roles and says why.
        assertThat(item(owned, profile).get("responsibleBasis")).isEqualTo("roles");
        assertThat(item(owned, profile).get("responsibleMembershipId")).isNull();
        assertThat(item(owned, profile).get("loadOwnerMembershipId")).isNull();
        assertThat(item(owned, profile).get("namedPersonCannotAct")).isEqualTo(true);

        // An explicit assignment wins over the load owner. Accounting can't upload a POD, so it can't be given one.
        assertThat(ownership(manager, orgA, "POST", "/api/v1/work/items/" + pod + "/assign", Map.of("expectedVersion", 0,
                "assigneeMembershipId", membershipA.toString())).then().statusCode(409).extract().<String>path("code"))
                .isEqualTo("assignee-cannot-act");
        ownership(manager, orgA, "POST", "/api/v1/work/items/" + pod + "/assign", Map.of("expectedVersion", 0,
                "assigneeMembershipId", dispatcher2Member.toString(), "reason", "Dispatcher 2 has the driver's phone")).then().statusCode(200);
        JsonPath assigned = work(accountingA, orgA, "").then().extract().jsonPath();
        assertThat(item(assigned, pod).get("responsibleBasis")).isEqualTo("assignment");
        assertThat(item(assigned, pod).get("responsibleMembershipId")).isEqualTo(dispatcher2Member.toString());
        assertThat(item(assigned, pod).get("assignmentVersion")).isEqualTo(1);
        assertThat(item(assigned, pod).get("namedPersonCannotAct")).isEqualTo(false);
        assertThat(item(assigned, profile).get("responsibleBasis")).isEqualTo("roles");

        // Views: mine, waiting on others, team, unassigned.
        JsonPath second = work(dispatcher2, orgA, "?view=mine").then().statusCode(200).extract().jsonPath();
        assertThat(second.getList("items.id", String.class)).containsExactly(pod);
        assertThat(work(dispatcher, orgA, "?view=waiting").then().extract().jsonPath().getList("items.id", String.class)).contains(pod);
        assertThat(work(dispatcher, orgA, "?view=team").then().extract().jsonPath().getList("items.id", String.class)).contains(pod);
        assertThat(work(accountingA, orgA, "?view=unassigned").then().extract().jsonPath().getList("items.id", String.class))
                .doesNotContain(pod).contains(profile);
        assertThat(second.getInt("views.mine")).isEqualTo(1);

        // A person who is no longer active is skipped safely: the load owner applies again, and it says so.
        admin("UPDATE fleetops.membership SET status = 'suspended' WHERE id = ?", dispatcher2Member);
        Map<String, Object> fallback = item(work(accountingA, orgA, "").then().extract().jsonPath(), pod);
        assertThat(fallback.get("responsibleBasis")).isEqualTo("load_owner");
        assertThat(fallback.get("assignedMembershipId")).isNull();
        assertThat(fallback.get("namedPersonInactive")).isEqualTo(true);
        // An inactive person can't be named.
        assertThat(ownership(manager, orgA, "PUT", "/api/v1/loads/" + load + "/owner", Map.of("expectedVersion", 1, "ownerMembershipId",
                dispatcher2Member.toString())).then().statusCode(400).extract().<String>path("code")).isEqualTo("invalid-person");

        // Unassign; the full history stays.
        ownership(manager, orgA, "POST", "/api/v1/work/items/" + pod + "/assign", Map.of("expectedVersion", 1)).then().statusCode(200);
        JsonPath history = given().auth().oauth2(ISSUER.accessToken(accountingA)).header(HEADER, orgA.toString())
                .get("/api/v1/work/items/" + pod + "/assignment").then().statusCode(200).extract().jsonPath();
        assertThat(history.getList("history.change", String.class)).containsExactly("assigned", "unassigned");
        assertThat(history.getList("history.reason", String.class)).containsExactly("Dispatcher 2 has the driver's phone", null);
        assertThat(texts("SELECT details->>'code' FROM fleetops.audit_event WHERE action LIKE 'work.%' AND organization_id = ?::uuid "
                + "ORDER BY occurred_at, id", orgA.toString())).containsExactly("set", "assigned", "unassigned");
    }

    @Test
    void FIN02_claimingAndGivingBackNeverGrantPermissions() throws SQLException {
        UUID load = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "CLM-1");
        String haul = propose(dispatcherA, orgA, load, line("line_haul", "2600.00", "CAD", null)).then().statusCode(201).extract().path("id");
        String d1 = "auth0|clm-d1-" + shortId();
        String d2 = "auth0|clm-d2-" + shortId();
        member(orgA, person(d1), "dispatcher");
        member(orgA, person(d2), "dispatcher");
        String pod = "POD_MISSING:" + load;
        String pending = "CHARGES_PENDING:" + load;
        String profile = "BILLING_PROFILE_INCOMPLETE:" + load;

        ownership(accountingA, orgA, "POST", "/api/v1/work/items/" + pending + "/claim", Map.of("expectedVersion", 0)).then().statusCode(200);
        // Accounting can't upload a POD, so it can't claim one; a dispatcher can't see billing items, so they aren't found.
        assertThat(ownership(accountingA, orgA, "POST", "/api/v1/work/items/" + pod + "/claim", Map.of("expectedVersion", 0)).then()
                .statusCode(409).extract().<String>path("code")).isEqualTo("cannot-act");
        ownership(d1, orgA, "POST", "/api/v1/work/items/" + profile + "/claim", Map.of("expectedVersion", 0)).then().statusCode(404);
        ownership(d1, orgA, "POST", "/api/v1/work/items/" + pod + "/claim", Map.of("expectedVersion", 0)).then().statusCode(200);
        assertThat(ownership(d2, orgA, "POST", "/api/v1/work/items/" + pod + "/claim", Map.of("expectedVersion", 1)).then()
                .statusCode(409).extract().<String>path("code")).isEqualTo("already-assigned");
        assertThat(ownership(d2, orgA, "POST", "/api/v1/work/items/" + pod + "/release", Map.of("expectedVersion", 1)).then()
                .statusCode(409).extract().<String>path("code")).isEqualTo("not-yours");
        ownership(d1, orgA, "POST", "/api/v1/work/items/" + pod + "/release", Map.of("expectedVersion", 1)).then().statusCode(200);
        ownership(d2, orgA, "POST", "/api/v1/work/items/" + pod + "/claim", Map.of("expectedVersion", 2)).then().statusCode(200);
        // Only owner, admin and manager assign others; a driver can't claim.
        ownership(accountingA, orgA, "POST", "/api/v1/work/items/" + pod + "/assign", Map.of("expectedVersion", 3)).then().statusCode(403);
        String driver = "auth0|clm-drv-" + shortId();
        member(orgA, person(driver), "driver");
        ownership(driver, orgA, "POST", "/api/v1/work/items/" + pod + "/claim", Map.of("expectedVersion", 3)).then().statusCode(403);
        // Assignment never grants permissions: neither support nor a dispatcher who didn't propose the charge can be
        // given it.
        // (An owner assigns here: a manager has no billing access, so billing items aren't visible to them.)
        String owner = "auth0|clm-own-" + shortId();
        member(orgA, person(owner), "owner");
        UUID d1Member = UUID.fromString(texts("SELECT m.id::text FROM fleetops.membership m JOIN fleetops.external_identity x ON x.user_id = m.user_id "
                + "WHERE x.subject = ?", d1).getFirst());
        UUID supportMember = member(orgA, person("auth0|clm-sup-" + shortId()), "support");
        assertThat(ownership(owner, orgA, "POST", "/api/v1/work/items/" + pending + "/assign", Map.of("expectedVersion", 1,
                "assigneeMembershipId", supportMember.toString())).then().statusCode(409).extract().<String>path("code"))
                .isEqualTo("assignee-cannot-act");
        // A dispatcher can't act on another person's pending charge (nor see billing items), so they can't be given it
        // either (#153 review: the recipient's actual actions, not their role); and they still can't approve it.
        assertThat(ownership(owner, orgA, "POST", "/api/v1/work/items/" + pending + "/assign", Map.of("expectedVersion", 1,
                "assigneeMembershipId", d1Member.toString())).then().statusCode(409).extract().<String>path("code"))
                .isEqualTo("assignee-cannot-act");
        decide(d1, orgA, load, haul, "approve", Map.of("expectedVersion", 1)).then().statusCode(403);
    }

    @Test
    void FIN02_twoPeopleClaimingAtOnceGiveTheItemToOne() throws Exception {
        UUID load = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "RACE-1");
        String d1 = "auth0|race-d1-" + shortId();
        String d2 = "auth0|race-d2-" + shortId();
        member(orgA, person(d1), "dispatcher");
        member(orgA, person(d2), "dispatcher");
        String pod = "POD_MISSING:" + load;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
            List<java.util.concurrent.Future<Integer>> results = new java.util.ArrayList<>();
            for (String who : List.of(d1, d2)) {
                results.add(pool.submit(() -> {
                    start.await();
                    return ownership(who, orgA, "POST", "/api/v1/work/items/" + pod + "/claim", Map.of("expectedVersion", 0)).statusCode();
                }));
            }
            start.countDown();
            List<Integer> codes = new java.util.ArrayList<>();
            for (var f : results) {
                codes.add(f.get(30, java.util.concurrent.TimeUnit.SECONDS));
            }
            assertThat(codes).containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdownNow();
        }
        assertThat(texts("SELECT change FROM fleetops.work_assignment_event WHERE item_key = ? ORDER BY version", pod))
                .containsExactly("claimed");
    }

    @Test
    void SEC06_ownershipNeverCrossesCompanies() throws SQLException {
        UUID load = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "XCO-1");
        String managerA = "auth0|xco-ma-" + shortId();
        String managerB = "auth0|xco-mb-" + shortId();
        member(orgA, person(managerA), "manager");
        member(orgB, person(managerB), "manager");
        String pod = "POD_MISSING:" + load;
        ownership(managerB, orgB, "POST", "/api/v1/work/items/" + pod + "/assign", Map.of("expectedVersion", 0, "assigneeMembershipId",
                membershipB.toString())).then().statusCode(404);
        ownership(managerB, orgB, "PUT", "/api/v1/loads/" + load + "/owner", Map.of("expectedVersion", 0)).then().statusCode(404);
        given().auth().oauth2(ISSUER.accessToken(managerB)).header(HEADER, orgB.toString()).get("/api/v1/work/items/" + pod + "/assignment")
                .then().statusCode(404);
        // Someone from another company can't be named here.
        assertThat(ownership(managerA, orgA, "PUT", "/api/v1/loads/" + load + "/owner", Map.of("expectedVersion", 0, "ownerMembershipId",
                membershipB.toString())).then().statusCode(400).extract().<String>path("code")).isEqualTo("invalid-person");
        assertThat(ownership(managerA, orgA, "POST", "/api/v1/work/items/" + pod + "/assign", Map.of("expectedVersion", 0,
                "assigneeMembershipId", membershipB.toString())).then().statusCode(400).extract().<String>path("code")).isEqualTo("invalid-person");
        assertThat(texts("SELECT item_key FROM fleetops.work_assignment WHERE item_key = ?", pod)).isEmpty();
    }

    @Test
    void FIN02_aReturningBlockerKeepsItsAssigneeWhileTheyAreActive() throws SQLException {
        UUID load = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "RET-1");
        String pending = "CHARGES_PENDING:" + load;
        String first = propose(dispatcherA, orgA, load, line("line_haul", "2600.00", "CAD", null)).then().statusCode(201).extract().path("id");
        ownership(accountingA, orgA, "POST", "/api/v1/work/items/" + pending + "/claim", Map.of("expectedVersion", 0)).then().statusCode(200);
        decide(accounting2A, orgA, load, first, "approve", Map.of("expectedVersion", 1)).then().statusCode(200);
        assertThat(work(accountingA, orgA, "").then().extract().jsonPath().getList("items.id", String.class)).doesNotContain(pending);
        // A new charge brings the same blocker back, with the same ID: it is still accounting's.
        Map<String, Object> fuel = line("fuel_surcharge", "180.00", "CAD", null);
        propose(dispatcherA, orgA, load, fuel).then().statusCode(201);
        Map<String, Object> back = item(work(accountingA, orgA, "").then().extract().jsonPath(), pending);
        assertThat(back.get("responsibleBasis")).isEqualTo("assignment");
        assertThat(back.get("responsibleMembershipId")).isEqualTo(membershipA.toString());
        // If that person is no longer active, it falls back (here to the roles: the load has no owner).
        admin("UPDATE fleetops.membership SET status = 'suspended' WHERE id = ?", membershipA);
        Map<String, Object> fell = item(work(accounting2A, orgA, "").then().extract().jsonPath(), pending);
        assertThat(fell.get("responsibleBasis")).isEqualTo("roles");
        assertThat(fell.get("namedPersonInactive")).isEqualTo(true);
    }

    @Test
    void SEC06_assignmentHistoryAndCommandsFollowWhoMaySeeTheItem() throws SQLException {
        UUID load = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "VIS-1");
        propose(dispatcherA, orgA, load, line("line_haul", "2600.00", "CAD", null)).then().statusCode(201);
        String pending = "CHARGES_PENDING:" + load;
        String pod = "POD_MISSING:" + load;
        ownership(accountingA, orgA, "POST", "/api/v1/work/items/" + pending + "/claim",
                Map.of("expectedVersion", 0, "reason", "Customer says the rate is wrong")).then().statusCode(200);
        String manager = "auth0|vis-mgr-" + shortId();
        String owner = "auth0|vis-own-" + shortId();
        member(orgA, person(manager), "manager");
        member(orgA, person(owner), "owner");
        // No billing access: a billing item's history, reasons and commands are all "not found".
        for (String who : List.of(dispatcherA, manager)) {
            given().auth().oauth2(ISSUER.accessToken(who)).header(HEADER, orgA.toString())
                    .get("/api/v1/work/items/" + pending + "/assignment").then().statusCode(404);
            ownership(who, orgA, "POST", "/api/v1/work/items/" + pending + "/claim", Map.of("expectedVersion", 1)).then().statusCode(404);
            ownership(who, orgA, "POST", "/api/v1/work/items/" + pending + "/release", Map.of("expectedVersion", 1)).then().statusCode(404);
        }
        ownership(manager, orgA, "POST", "/api/v1/work/items/" + pending + "/assign", Map.of("expectedVersion", 1)).then().statusCode(404);
        // Operational items stay visible to them.
        given().auth().oauth2(ISSUER.accessToken(dispatcherA)).header(HEADER, orgA.toString())
                .get("/api/v1/work/items/" + pod + "/assignment").then().statusCode(200);
        // Another company: not found either.
        given().auth().oauth2(ISSUER.accessToken(accountingB)).header(HEADER, orgB.toString())
                .get("/api/v1/work/items/" + pending + "/assignment").then().statusCode(404);
        // Someone with billing access sees it, and the owner can unassign it.
        JsonPath seen = given().auth().oauth2(ISSUER.accessToken(accounting2A)).header(HEADER, orgA.toString())
                .get("/api/v1/work/items/" + pending + "/assignment").then().statusCode(200).extract().jsonPath();
        assertThat(seen.getList("history.reason", String.class)).containsExactly("Customer says the rate is wrong");
        ownership(owner, orgA, "POST", "/api/v1/work/items/" + pending + "/assign", Map.of("expectedVersion", 1)).then().statusCode(200);
    }

    @Test
    void FIN02_anAssigneeMustBeAbleToActOnThatItemNotJustHoldTheRole() throws SQLException {
        UUID load = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "ELG-1");
        String owner = "auth0|elg-own-" + shortId();
        member(orgA, person(owner), "owner");
        // A pending charge proposed by dispatcherA. The dispatcher role is among its responsible roles (a proposer may
        // withdraw), but another dispatcher can neither withdraw nor approve it, and can't see billing items at all:
        // the role alone isn't enough.
        propose(dispatcherA, orgA, load, line("line_haul", "2600.00", "CAD", null)).then().statusCode(201);
        String pending = "CHARGES_PENDING:" + load;
        UUID otherDispatcher = member(orgA, person("auth0|elg-d2-" + shortId()), "dispatcher");
        assertThat(ownership(owner, orgA, "POST", "/api/v1/work/items/" + pending + "/assign", Map.of("expectedVersion", 0,
                "assigneeMembershipId", otherDispatcher.toString())).then().statusCode(409).extract().<String>path("code"))
                .isEqualTo("assignee-cannot-act");
        // An accountant who didn't propose it can approve it, so they can be given it.
        UUID approver = UUID.fromString(texts("SELECT m.id::text FROM fleetops.membership m JOIN fleetops.external_identity x ON x.user_id = m.user_id "
                + "WHERE x.subject = ?", accounting2A).getFirst());
        ownership(owner, orgA, "POST", "/api/v1/work/items/" + pending + "/assign", Map.of("expectedVersion", 0,
                "assigneeMembershipId", approver.toString())).then().statusCode(200);

        // Separation of duties: a closed problem still holding billing can only be released, and never by whoever set
        // the hold, so that person can't be given it; another manager can.
        String m1 = "auth0|elg-m1-" + shortId();
        UUID m1Member = member(orgA, person(m1), "manager");
        UUID m2Member = member(orgA, person("auth0|elg-m2-" + shortId()), "manager");
        String hold = given().auth().oauth2(ISSUER.accessToken(m1)).header(HEADER, orgA.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("type", "rate_dispute", "priority", "high", "billingImpact", "hold", "responsibleMembershipId", m1Member.toString(),
                        "summary", "Rate dispute")).post("/api/v1/loads/" + load + "/problems").then().statusCode(201).extract().path("problemId");
        given().auth().oauth2(ISSUER.accessToken(m1)).header(HEADER, orgA.toString()).header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(ContentType.JSON).body(Map.of("expectedVersion", 1, "text", "Customer agreed"))
                .post("/api/v1/loads/" + load + "/problems/" + hold + "/resolve").then().statusCode(200);
        String held = "PROBLEM:" + hold;
        assertThat(ownership(owner, orgA, "POST", "/api/v1/work/items/" + held + "/assign", Map.of("expectedVersion", 0,
                "assigneeMembershipId", m1Member.toString())).then().statusCode(409).extract().<String>path("code"))
                .isEqualTo("assignee-cannot-act");
        ownership(owner, orgA, "POST", "/api/v1/work/items/" + held + "/assign", Map.of("expectedVersion", 0,
                "assigneeMembershipId", m2Member.toString())).then().statusCode(200);

        // Changed permissions: the POD holder becomes support, so they can't act; the list falls back and says so,
        // and someone who can act may claim it.
        String pod = "POD_MISSING:" + load;
        String d3 = "auth0|elg-d3-" + shortId();
        UUID d3Member = member(orgA, person(d3), "dispatcher");
        ownership(owner, orgA, "POST", "/api/v1/work/items/" + pod + "/assign", Map.of("expectedVersion", 0,
                "assigneeMembershipId", d3Member.toString())).then().statusCode(200);
        admin("UPDATE fleetops.membership_role SET role = 'support' WHERE membership_id = ?", d3Member);
        Map<String, Object> stale = item(work(accountingA, orgA, "").then().extract().jsonPath(), pod);
        assertThat(stale.get("namedPersonCannotAct")).isEqualTo(true);
        assertThat(stale.get("responsibleBasis")).isEqualTo("roles");
        String d4 = "auth0|elg-d4-" + shortId();
        member(orgA, person(d4), "dispatcher");
        ownership(d4, orgA, "POST", "/api/v1/work/items/" + pod + "/claim", Map.of("expectedVersion", 1)).then().statusCode(200);
    }

    @Test
    void DSP11_giveBackRemovesOnlyAnExplicitAssignmentNotTheProblemsResponsiblePerson() throws SQLException {
        UUID load = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "GB-1");
        String id = problem(accountingA, orgA, load, "delay", "none").then().statusCode(201).extract().path("problemId");
        String item = "PROBLEM:" + id;
        assertThat(item(work(accountingA, orgA, "").then().extract().jsonPath(), item).get("responsibleBasis")).isEqualTo("problem_responsible");
        // The responsible person comes from the problem: giving it back here isn't the way to change it.
        assertThat(ownership(accountingA, orgA, "POST", "/api/v1/work/items/" + item + "/release", Map.of("expectedVersion", 0)).then()
                .statusCode(409).extract().<String>path("code")).isEqualTo("change-problem-responsible");
        // Another person claims it explicitly, then gives it back: responsibility returns to the problem's person.
        ownership(accounting2A, orgA, "POST", "/api/v1/work/items/" + item + "/claim", Map.of("expectedVersion", 0)).then().statusCode(200);
        assertThat(item(work(accountingA, orgA, "").then().extract().jsonPath(), item).get("responsibleBasis")).isEqualTo("assignment");
        ownership(accounting2A, orgA, "POST", "/api/v1/work/items/" + item + "/release", Map.of("expectedVersion", 1)).then().statusCode(200);
        Map<String, Object> back = item(work(accountingA, orgA, "").then().extract().jsonPath(), item);
        assertThat(back.get("responsibleBasis")).isEqualTo("problem_responsible");
        assertThat(back.get("responsibleMembershipId")).isEqualTo(membershipA.toString());
    }

    @Test
    void DSP11_eligibleAssigneesMatchWhatAssignAcceptsAndSayWhy() throws SQLException {
        UUID load = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "G5-1");
        String owner = "auth0|g5-own-" + shortId();
        member(orgA, person(owner), "owner");
        member(orgA, person("auth0|g5-drv-" + shortId()), "driver");
        propose(dispatcherA, orgA, load, line("line_haul", "2600.00", "CAD", null)).then().statusCode(201);
        String pending = "CHARGES_PENDING:" + load;

        // Every person the lookup calls eligible is accepted by assign; everyone else is refused with assignee-cannot-act.
        List<Map<String, Object>> people = eligible(owner, pending).getList("people");
        assertThat(people).isNotEmpty();
        assertThat(people).extracting(p -> p.get("roles")).noneMatch(r -> r.equals(List.of("driver")));
        for (Map<String, Object> p : people) {
            int version = eligible(owner, pending).getInt("assignmentVersion");
            Response answer = ownership(owner, orgA, "POST", "/api/v1/work/items/" + pending + "/assign",
                    Map.of("expectedVersion", version, "assigneeMembershipId", p.get("membershipId")));
            if (Boolean.TRUE.equals(p.get("eligible"))) {
                answer.then().statusCode(200);
            } else {
                assertThat(answer.then().statusCode(409).extract().<String>path("code")).as("%s", p).isEqualTo("assignee-cannot-act");
            }
        }
        // Reasons: a dispatcher who didn't propose it can't see billing items; a colleague accountant can take it.
        Map<String, Object> afterLoop = byName(eligible(owner, pending), accounting2A);
        assertThat(afterLoop.get("eligible")).isEqualTo(true);
        UUID otherDispatcher = member(orgA, person("auth0|g5-d2-" + shortId()), "dispatcher");
        assertThat(byId(eligible(owner, pending), otherDispatcher).get("reason")).isEqualTo("cannot-see");
        // The current holder is marked.
        int version = eligible(owner, pending).getInt("assignmentVersion");
        UUID approver = membershipOf(accounting2A);
        ownership(owner, orgA, "POST", "/api/v1/work/items/" + pending + "/assign", Map.of("expectedVersion", version,
                "assigneeMembershipId", approver.toString())).then().statusCode(200);
        assertThat(byId(eligible(owner, pending), approver).get("current")).isEqualTo(true);

        // Separation of duties: the manager who set a hold can't be given its release, and the lookup says why.
        String m1 = "auth0|g5-m1-" + shortId();
        UUID m1Member = member(orgA, person(m1), "manager");
        UUID m2Member = member(orgA, person("auth0|g5-m2-" + shortId()), "manager");
        String hold = given().auth().oauth2(ISSUER.accessToken(m1)).header(HEADER, orgA.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("type", "rate_dispute", "priority", "high", "billingImpact", "hold", "responsibleMembershipId", m1Member.toString(),
                        "summary", "Rate dispute")).post("/api/v1/loads/" + load + "/problems").then().statusCode(201).extract().path("problemId");
        given().auth().oauth2(ISSUER.accessToken(m1)).header(HEADER, orgA.toString()).header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(ContentType.JSON).body(Map.of("expectedVersion", 1, "text", "Customer agreed"))
                .post("/api/v1/loads/" + load + "/problems/" + hold + "/resolve").then().statusCode(200);
        JsonPath held = eligible(owner, "PROBLEM:" + hold);
        assertThat(byId(held, m1Member).get("reason")).isEqualTo("set-this-hold");
        assertThat(byId(held, m2Member).get("eligible")).isEqualTo(true);
        // Accounting sees the hold (operational) but can't release it.
        assertThat(byId(held, membershipA).get("reason")).isEqualTo("cannot-act");
    }

    @Test
    void DSP11_eligibleAssigneesAndPeopleNeedTheRightAccessAndStayInTheOrganization() throws SQLException {
        UUID load = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "G5-2");
        propose(dispatcherA, orgA, load, line("line_haul", "2600.00", "CAD", null)).then().statusCode(201);
        String pending = "CHARGES_PENDING:" + load;
        String manager = "auth0|g5-mgr-" + shortId();
        member(orgA, person(manager), "manager");
        String supportA = "auth0|g5-sup-" + shortId();
        member(orgA, person(supportA), "support");

        // Only assigners may ask; an assigner who can't see the item gets 404, as for assign.
        given().auth().oauth2(ISSUER.accessToken(dispatcherA)).header(HEADER, orgA.toString())
                .get("/api/v1/work/items/" + pending + "/eligible-assignees").then().statusCode(403);
        given().auth().oauth2(ISSUER.accessToken(manager)).header(HEADER, orgA.toString())
                .get("/api/v1/work/items/" + pending + "/eligible-assignees").then().statusCode(404);
        // Another organization's assigner gets 404 for this organization's item.
        String ownerB = "auth0|g5-ownb-" + shortId();
        member(orgB, person(ownerB), "owner");
        given().auth().oauth2(ISSUER.accessToken(ownerB)).header(HEADER, orgB.toString())
                .get("/api/v1/work/items/" + pending + "/eligible-assignees").then().statusCode(404);

        // People: names and status for every office role, no contact details; a person named in history stays listed
        // after leaving, marked inactive and without a name (the database shows an account only through an active
        // membership).
        UUID gone = member(orgA, person("auth0|g5-gone-" + shortId()), "dispatcher");
        ownership(adminA, orgA, "POST", "/api/v1/work/items/POD_MISSING:" + load + "/assign", Map.of("expectedVersion", 0,
                "assigneeMembershipId", gone.toString())).then().statusCode(200);
        admin("UPDATE fleetops.membership SET status = 'suspended' WHERE id = ?", gone);
        JsonPath people = given().auth().oauth2(ISSUER.accessToken(supportA)).header(HEADER, orgA.toString())
                .get("/api/v1/work/people").then().statusCode(200).extract().jsonPath();
        List<Map<String, Object>> list = people.getList("$");
        assertThat(list).allSatisfy(p -> assertThat(p.keySet()).containsExactlyInAnyOrder("membershipId", "displayName", "active"));
        assertThat(list).anySatisfy(p -> {
            assertThat(p.get("membershipId")).isEqualTo(gone.toString());
            assertThat(p.get("active")).isEqualTo(false);
            assertThat(p.get("displayName")).isNull();
        });
        assertThat(people.getList("membershipId", String.class)).contains(membershipA.toString());
        // Organization B sees none of A's people.
        assertThat(given().auth().oauth2(ISSUER.accessToken(accountingB)).header(HEADER, orgB.toString()).get("/api/v1/work/people")
                .then().statusCode(200).extract().jsonPath().getList("membershipId", String.class))
                .doesNotContain(membershipA.toString(), gone.toString()).contains(membershipB.toString());
    }

    @Test
    void DSP11_eligibleAssigneesStayQuickForALargeOffice() throws SQLException {
        UUID load = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "G5-3");
        propose(dispatcherA, orgA, load, line("line_haul", "2600.00", "CAD", null)).then().statusCode(201);
        for (int n = 0; n < 60; n++) {
            member(orgA, person("auth0|g5-many-d" + n + "-" + shortId()), "dispatcher");
        }
        for (int n = 0; n < 20; n++) {
            member(orgA, person("auth0|g5-many-a" + n + "-" + shortId()), "accounting");
        }
        long started = System.nanoTime();
        JsonPath answer = eligible(adminA, "CHARGES_PENDING:" + load);
        long millis = (System.nanoTime() - started) / 1_000_000;
        assertThat(answer.getList("people")).hasSizeGreaterThanOrEqualTo(85);
        // A smoke bound for CI, not a benchmark: people who can't see the item or whose roles can't resolve it are
        // answered without working out the list for them.
        assertThat(millis).isLessThan(15_000);
    }

    @Test
    void DSP11_eligibleAssigneesMakeAFixedNumberOfQueriesWhateverTheStaffSize() throws SQLException {
        // G-5 performance: the load's facts are read once per request; each person is judged without database work.
        UUID load = deliveredLoadWithTermsIn(orgA, accountingA, "CAD", "G5-Q");
        propose(dispatcherA, orgA, load, line("line_haul", "2600.00", "CAD", null)).then().statusCode(201);
        String held = "PROBLEM:" + problem(accountingA, orgA, load, "damaged_freight", "hold").then().statusCode(201)
                .extract().<String>path("problemId");
        String pending = "CHARGES_PENDING:" + load;
        for (int n = 0; n < 2; n++) {
            member(orgA, person("auth0|g5-q-small-" + n + "-" + shortId()), "accounting");
        }
        long[] small = measure(pending, held);

        // Many more people whose roles resolve the items, so every one of them is judged in full.
        for (int n = 0; n < 60; n++) {
            member(orgA, person("auth0|g5-q-acc-" + n + "-" + shortId()), "accounting");
        }
        for (int n = 0; n < 20; n++) {
            member(orgA, person("auth0|g5-q-mgr-" + n + "-" + shortId()), "manager");
        }
        long[] large = measure(pending, held);

        assertThat(small[0]).as("queries for a small office (charges item)").isPositive().isLessThanOrEqualTo(60);
        assertThat(large[0]).as("queries with 80 more people (charges item), small office %d", small[0]).isEqualTo(small[0]);
        assertThat(large[1]).as("queries with 80 more people (problem item), small office %d", small[1]).isEqualTo(small[1]);
        // A smoke bound for CI, not a benchmark.
        assertThat(large[2]).as("milliseconds for the large office").isLessThan(5_000);
        // The large office's accountants were really judged: they can approve the dispatcher's charge.
        List<Map<String, Object>> people = eligible(adminA, pending).getList("people");
        assertThat(people.stream().filter(p -> Boolean.TRUE.equals(p.get("eligible")))
                .filter(p -> ((List<?>) p.get("roles")).contains("accounting")).count()).isGreaterThanOrEqualTo(62);
    }

    /** Queries for the charges item, queries for the problem item, and the slower of the two in milliseconds. */
    private long[] measure(String pending, String held) {
        eligible(adminA, pending); // warm up: first-use work (caches, prepared statements) is not counted
        QueryCounter.reset();
        long started = System.nanoTime();
        eligible(adminA, pending);
        long charges = QueryCounter.count();
        long millis = (System.nanoTime() - started) / 1_000_000;
        QueryCounter.reset();
        started = System.nanoTime();
        eligible(adminA, held);
        long problem = QueryCounter.count();
        millis = Math.max(millis, (System.nanoTime() - started) / 1_000_000);
        return new long[] {charges, problem, millis};
    }

    private JsonPath eligible(String subject, String itemId) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, orgA.toString())
                .get("/api/v1/work/items/" + itemId + "/eligible-assignees").then().statusCode(200).extract().jsonPath();
    }

    private static Map<String, Object> byId(JsonPath answer, UUID member) {
        List<Map<String, Object>> people = answer.getList("people");
        return people.stream().filter(p -> member.toString().equals(p.get("membershipId"))).findFirst().orElseThrow();
    }

    private static Map<String, Object> byName(JsonPath answer, String subject) throws SQLException {
        return byId(answer, membershipOf(subject));
    }

    private static UUID membershipOf(String subject) throws SQLException {
        return UUID.fromString(texts("SELECT m.id::text FROM fleetops.membership m JOIN fleetops.external_identity x ON x.user_id = m.user_id "
                + "WHERE x.subject = ?", subject).getFirst());
    }

    @Test
    void FIN02_actionRequiredReadsManyLoadsInBatchesNotOneQueryPerLoad() throws SQLException {
        // 230 delivered loads, more than one batch of 200; each has no POD, no customer and no line haul.
        UUID maker = member(orgA, person("auth0|perf-" + shortId()), "dispatcher");
        admin("""
                WITH o AS (INSERT INTO fleetops.freight_order (organization_id, reference, created_by_membership)
                           SELECT ?, 'PERF-' || lpad(g::text, 3, '0'), ? FROM generate_series(1, 230) g RETURNING organization_id, id),
                     l AS (INSERT INTO fleetops.freight_load (organization_id, order_id) SELECT organization_id, id FROM o RETURNING organization_id, id)
                INSERT INTO fleetops.load_stop (organization_id, load_id, sequence, stop_type, location_label)
                SELECT l.organization_id, l.id, s.seq, s.kind, 'Synthetic place' FROM l, (VALUES (1, 'pickup'), (2, 'delivery')) AS s (seq, kind)
                """, orgA, maker);
        for (String step : new String[] {"dispatched", "in_transit", "delivered"}) {
            admin("UPDATE fleetops.freight_load SET status = ? WHERE organization_id = ?", step, orgA);
        }
        admin("""
                INSERT INTO fleetops.stop_event (organization_id, load_id, stop_id, event_type, occurred_at, recorded_by_membership)
                SELECT organization_id, load_id, id, 'departed', '2026-12-01 10:00+00'::timestamptz, ? FROM fleetops.load_stop
                WHERE organization_id = ? AND sequence = 2""", maker, orgA);
        long started = System.nanoTime();
        JsonPath page = work(accountingA, orgA, "?size=200").then().statusCode(200).extract().jsonPath();
        long millis = (System.nanoTime() - started) / 1_000_000;
        assertThat(page.getInt("counts.POD_MISSING")).isEqualTo(230);
        assertThat(page.getInt("counts.BILLING_CUSTOMER_MISSING")).isEqualTo(230);
        assertThat(page.getInt("counts.LINE_HAUL_MISSING")).isEqualTo(230);
        assertThat(page.getInt("total")).isEqualTo(690);
        assertThat(page.getList("items")).hasSize(200);
        // A smoke bound for CI, not a benchmark: queries are batched (a fixed number per 200 loads).
        assertThat(millis).isLessThan(15_000);
    }

    @Test
    void FIN02_anApprovalRacingATermsAmendmentNeverLeavesAWrongCurrencyUnflagged() throws Exception {
        UUID load = deliveredLoadWithTerms(orgA, "CAD", "RDY-7");
        String haul = propose(dispatcherA, orgA, load, line("line_haul", "2800.00", "CAD", null)).then().statusCode(201).extract().path("id");
        UUID order = orderOfLoad(load);
        UUID customer = UUID.fromString(texts("SELECT customer_id::text FROM fleetops.order_customer WHERE order_id = ?::uuid",
                order.toString()).getFirst());
        admin("UPDATE fleetops.customer SET billing_currency = 'USD', version = version + 1 WHERE id = ?", customer);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Response> approval = pool.submit(() -> {
                go.await();
                return decide(accounting2A, orgA, load, haul, "approve", Map.of("expectedVersion", 1));
            });
            Future<Response> amendment = pool.submit(() -> {
                go.await();
                return amendTerms(accountingA, orgA, order);
            });
            go.countDown();
            assertThat(amendment.get().statusCode()).isEqualTo(201);
            approval.get();
        } finally {
            pool.shutdownNow();
        }
        // Whichever went first, the queue tells the truth: either the CAD charge was approved before the change and is now
        // flagged, or the approval was refused and the charge is still waiting.
        JsonPath item = item(accountingA, orgA, load);
        String status = texts("SELECT status FROM fleetops.charge WHERE id = ?::uuid", haul).getFirst();
        if (status.equals("approved")) {
            assertThat(check(item, "CURRENCY_MISMATCH").get("chargeIds")).isEqualTo(List.of(haul));
        } else {
            assertThat(status).isEqualTo("proposed");
            assertThat(check(item, "CHARGES_PENDING").get("chargeIds")).isEqualTo(List.of(haul));
        }
        assertThat(codes(item)).contains("LINE_HAUL_MISSING");
        assertThat(item.getBoolean("ready")).isFalse();
    }

    @Test
    void SEC06_anotherCompanysChargesNeverReachThisQueue() throws SQLException {
        UUID mine = deliveredLoadWithTerms(orgA, "CAD", "RDY-8");
        UUID theirs = deliveredLoadWithTermsIn(orgB, accountingB, "CAD", "RDY-B");
        propose(accountingB, orgB, theirs, line("line_haul", "999.00", "CAD", null)).then().statusCode(201);
        JsonPath page = given().auth().oauth2(ISSUER.accessToken(accountingA)).header(HEADER, orgA.toString())
                .get("/api/v1/billing/readiness").jsonPath();
        assertThat(page.getList("items.loadId")).containsExactly(mine.toString());
        assertThat(page.getList("amounts")).isEmpty();
        assertThat(given().auth().oauth2(ISSUER.accessToken(dispatcherA)).header(HEADER, orgA.toString())
                .get("/api/v1/billing/readiness").statusCode()).isEqualTo(403); // billing.read is still owner, admin, accounting
    }

    // ---- helpers -----------------------------------------------------------------------------

    private static JsonPath item(String subject, UUID org, UUID load) {
        JsonPath page = given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, org.toString())
                .get("/api/v1/billing/readiness?size=200").then().statusCode(200).extract().jsonPath();
        List<String> ids = page.getList("items.loadId");
        int index = ids.indexOf(load.toString());
        assertThat(index).as("load in the queue").isNotNegative();
        return new JsonPath(page.prettify()).setRootPath("items[" + index + "]");
    }

    private static List<String> codes(JsonPath item) {
        return item.getList("checks.code");
    }

    private static Map<String, Object> check(JsonPath item, String code) {
        List<Map<String, Object>> checks = item.getList("checks");
        return checks.stream().filter(c -> code.equals(c.get("code"))).findFirst()
                .orElseThrow(() -> new AssertionError("no " + code + " in " + codes(item)));
    }

    private Response problem(String subject, UUID org, UUID load, String type, String impact) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, org.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("type", type, "priority", "critical", "billingImpact", impact,
                        "responsibleMembershipId", membershipA.toString(), "summary", "Synthetic " + type))
                .post("/api/v1/loads/" + load + "/problems");
    }

    /** Fills the billing contact fields of the load's customer (so BILLING_PROFILE_INCOMPLETE goes away). */
    private static void completeProfile(UUID load) throws SQLException {
        admin("""
                UPDATE fleetops.customer c SET billing_email = 'ap@synthetic.example', address_line1 = '1 Synthetic Way', city = 'Calgary',
                       region = 'AB', postal_code = 'T2P 0A1', country = 'CA', version = c.version + 1
                FROM fleetops.order_customer oc JOIN fleetops.freight_load l ON l.organization_id = oc.organization_id AND l.order_id = oc.order_id
                WHERE c.organization_id = oc.organization_id AND c.id = oc.customer_id AND l.id = ?""", load);
    }

    private static Response ownership(String subject, UUID org, String method, String path, Map<String, Object> body) {
        var request = given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, org.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON).body(body);
        return method.equals("PUT") ? request.put(path) : request.post(path);
    }

    private static Response work(String subject, UUID org, String query) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, org.toString()).get("/api/v1/work/action-required" + query);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> item(JsonPath page, String id) {
        List<Map<String, Object>> items = page.getList("items");
        return items.stream().filter(i -> id.equals(i.get("id"))).findFirst()
                .orElseThrow(() -> new AssertionError("no item " + id + " in " + page.getList("items.id")));
    }

    /** A synthetic planned (not delivered) load with a pickup and a delivery. */
    private static UUID plannedLoad(UUID org, String reference) throws SQLException {
        UUID maker = member(org, person("auth0|rdy-plan-" + shortId()), "dispatcher");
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
            s.setString(2, reference);
            s.setObject(3, maker);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> checks(JsonPath item, String code) {
        return item.getList("checks", Map.class).stream().map(m -> (Map<String, Object>) m)
                .filter(m -> code.equals(m.get("code"))).toList();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> charges(JsonPath item, String code) {
        return (List<Map<String, Object>>) check(item, code).get("charges");
    }

    private static Map<String, Object> withDocument(Map<String, Object> line, UUID document) {
        Map<String, Object> evidence = new HashMap<>();
        Object reference = line.get("evidence") instanceof Map<?, ?> m ? m.get("reference") : null;
        if (reference != null) {
            evidence.put("reference", reference);
        }
        evidence.put("documentId", document.toString());
        line.put("evidence", evidence);
        return line;
    }

    /** A synthetic stored document (as the documents module stores a file that passed the virus scan). */
    private static UUID storedDocument(UUID org, UUID load, String type, UUID uploader) throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.document (id, organization_id, load_id, document_type, version, content_type, size_bytes, sha256, "
                + "file_name, storage_key, uploaded_by_membership) VALUES (?, ?, ?, ?, (SELECT coalesce(max(version), 0) + 1 FROM "
                + "fleetops.document WHERE load_id = ? AND document_type = ?), 'application/pdf', 10, ?, 'synthetic.pdf', ?, ?)",
                id, org, load, type, load, type, "0".repeat(64), org + "/" + load + "/" + id, uploader);
        return id;
    }

    private static Map<String, Object> line(String type, String amount, String currency, String reference) {
        Map<String, Object> line = new HashMap<>();
        line.put("type", type);
        line.put("unitAmount", amount);
        line.put("currency", currency);
        line.put("termsVersion", 1);
        line.put("taxable", false);
        if (reference != null) {
            line.put("evidence", Map.of("reference", reference));
        }
        return line;
    }

    private static Response propose(String subject, UUID org, UUID load, Map<String, Object> body) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, org.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON).body(body)
                .post("/api/v1/loads/" + load + "/charges");
    }

    private static Response decide(String subject, UUID org, UUID load, String charge, String action, Map<String, Object> body) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, org.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON).body(body)
                .post("/api/v1/loads/" + load + "/charges/" + charge + "/" + action);
    }

    private static Response amendTerms(String subject, UUID org, UUID order) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, org.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("reason", "customer_profile_updated", "expectedVersion", 1)).post("/api/v1/orders/" + order + "/terms");
    }

    private UUID deliveredLoadWithTerms(UUID org, String currency, String reference) throws SQLException {
        return deliveredLoadWithTermsIn(org, accountingA, currency, reference);
    }

    /** A delivered synthetic load whose order has a customer in {@code currency}, set through the API (terms version 1). */
    private static UUID deliveredLoadWithTermsIn(UUID org, String setter, String currency, String reference) throws SQLException {
        return deliveredLoadWithTermsIn(org, setter, currency, reference, "pod");
    }

    /** The same, for a customer whose profile requires these documents (captured into the order's terms). */
    private static UUID deliveredLoadWithTermsIn(UUID org, String setter, String currency, String reference, String... required)
            throws SQLException {
        UUID maker = member(org, person("auth0|rdy-maker-" + shortId()), "dispatcher");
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
            s.setString(2, reference);
            s.setObject(3, maker);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                load = rs.getObject(1, UUID.class);
            }
        }
        for (String step : new String[] {"dispatched", "in_transit", "delivered"}) {
            admin("UPDATE fleetops.freight_load SET status = ? WHERE id = ?", step, load);
        }
        admin("""
                INSERT INTO fleetops.stop_event (organization_id, load_id, stop_id, event_type, occurred_at, recorded_by_membership)
                SELECT organization_id, load_id, id, 'departed', '2026-12-01 10:00+00'::timestamptz, ? FROM fleetops.load_stop
                WHERE load_id = ? AND sequence = 2""", maker, load);
        UUID customer = UUID.randomUUID();
        admin("INSERT INTO fleetops.customer (id, organization_id, legal_name, billing_currency, payment_terms_days, created_by_membership, "
                + "updated_by_membership, required_documents) VALUES (?, ?, ?, ?, 30, ?, ?, ?::text[])", customer, org,
                "Synthetic Customer " + shortId(), currency, maker, maker, "{" + String.join(",", required) + "}");
        given().auth().oauth2(ISSUER.accessToken(setter)).header(HEADER, org.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("customerId", customer.toString())).put("/api/v1/orders/" + orderOfLoad(load) + "/customer")
                .then().statusCode(200);
        return load;
    }

    private static UUID orderOfLoad(UUID load) throws SQLException {
        return UUID.fromString(texts("SELECT order_id::text FROM fleetops.freight_load WHERE id = ?::uuid", load.toString()).getFirst());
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
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "rdy-" + shortId());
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
