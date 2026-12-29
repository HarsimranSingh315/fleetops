package ca.fleetops.documents;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import ca.fleetops.testsupport.FakeClamd;
import ca.fleetops.testsupport.PostgresIntegrationTest;
import ca.fleetops.testsupport.TestIssuer;
import io.restassured.RestAssured;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;

/**
 * WF-03 slice B (#91; DOC-01, DOC-02, DOC-04, DOC-05 POD only, CR-14, SEC-06) through the HTTP API with real
 * PostgreSQL and a stand-in virus scanner: a POD is checked, scanned, stored as a new version and downloaded;
 * wrong files, flagged files and a missing scanner store nothing. Synthetic files only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DocumentApiTest extends PostgresIntegrationTest {

    private static final TestIssuer ISSUER = new TestIssuer();
    private static final String HEADER = "FleetOps-Organization";
    private static final Path DOCUMENTS = temporaryFolder();
    private static final byte[] PDF = "%PDF-1.4\n% synthetic proof of delivery\n".getBytes(StandardCharsets.US_ASCII);
    /** The start of an HEIC photo (ftyp box, brand heic): still refused, pending clearance (#123). */
    private static final byte[] HEIC = {0, 0, 0, 0x18, 'f', 't', 'y', 'p', 'h', 'e', 'i', 'c', 0, 0, 0, 0, 'm', 'i', 'f', '1'};
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D, 'I', 'H', 'D', 'R'};

    @DynamicPropertySource
    static void identityAndDocuments(DynamicPropertyRegistry registry) {
        registry.add("fleetops.security.environment", () -> "test");
        registry.add("fleetops.security.issuer", () -> TestIssuer.ISSUER);
        registry.add("fleetops.security.audience", () -> TestIssuer.AUDIENCE);
        registry.add("fleetops.security.jwk-set-uri", ISSUER::jwkSetUri);
        registry.add("fleetops.documents.root", DOCUMENTS::toString);
        registry.add("fleetops.documents.clamd-port", FakeClamd::port);
        registry.add("fleetops.documents.scan-timeout", () -> "3s");
    }

    @LocalServerPort
    int port;

    private UUID orgA;
    private UUID orgB;
    private UUID ownerMembershipA;
    private String dispatcherA;
    private String dispatcherB;

    @BeforeEach
    void twoSyntheticCarriers() throws SQLException {
        RestAssured.port = port;
        FakeClamd.down = false;
        orgA = organization();
        orgB = organization();
        dispatcherA = "auth0|doc-a-" + shortId();
        dispatcherB = "auth0|doc-b-" + shortId();
        ownerMembershipA = member(orgA, person(dispatcherA), "dispatcher");
        member(orgB, person(dispatcherB), "dispatcher");
    }

    @AfterEach
    void scannerBackUp() {
        FakeClamd.down = false;
    }

    @Test
    void DOC04_aPodIsStoredAsANewVersionEachTimeAndEarlierVersionsStay() throws Exception {
        UUID load = deliveredLoad();
        JsonPath first = upload(dispatcherA, orgA, load, "POD 1001.pdf", PDF, UUID.randomUUID()).then().statusCode(201)
                .extract().jsonPath();
        assertThat(first.getInt("version")).isEqualTo(1);
        assertThat(first.getString("documentType")).isEqualTo("pod");
        assertThat(first.getString("contentType")).isEqualTo("application/pdf");
        assertThat(first.getString("fileName")).isEqualTo("POD 1001.pdf");
        assertThat(first.getLong("sizeBytes")).isEqualTo(PDF.length);
        assertThat(first.getString("sha256")).hasSize(64);
        assertThat(first.getString("uploaded")).endsWith("(UTC-06:00)");
        // A photo of the same POD, named .pdf by mistake: the type comes from the content.
        JsonPath second = upload(dispatcherA, orgA, load, "photo.pdf", PNG, UUID.randomUUID()).then().statusCode(201).extract().jsonPath();
        assertThat(second.getInt("version")).isEqualTo(2);
        assertThat(second.getString("contentType")).isEqualTo("image/png");
        assertThat(second.getString("fileName")).isEqualTo("photo.png");

        JsonPath listed = as(dispatcherA, orgA).get("/api/v1/loads/" + load + "/documents").then().statusCode(200).extract().jsonPath();
        assertThat(listed.getList("version", Integer.class)).containsExactly(2, 1);
        JsonPath pods = as(dispatcherA, orgA).get("/api/v1/documents/pods").then().statusCode(200).extract().jsonPath();
        assertThat(pods.getList("loadId", String.class)).containsExactly(load.toString());
        assertThat(pods.getInt("[0].version")).isEqualTo(2);

        // The first version downloads byte for byte, as an attachment, sandboxed.
        Response download = as(dispatcherA, orgA).get("/api/v1/loads/" + load + "/documents/" + first.getString("documentId") + "/content");
        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(download.asByteArray()).isEqualTo(PDF);
        assertThat(download.contentType()).startsWith("application/pdf");
        assertThat(download.header("Content-Disposition")).startsWith("attachment;").contains("POD 1001.pdf");
        assertThat(download.header("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(download.header("Content-Security-Policy")).endsWith("; sandbox");
        // Stored under IDs only; nothing left in quarantine.
        assertThat(Files.exists(DOCUMENTS.resolve("store").resolve(orgA + "/" + load + "/" + first.getString("documentId")))).isTrue();
        assertThat(quarantined()).isEmpty();
    }

    @Test
    void DOC04_supportingDocumentsGoThroughTheSamePipelineAndKeepTheirOwnVersions() throws Exception {
        UUID load = deliveredLoad();
        upload(dispatcherA, orgA, load, "pod.pdf", PDF, UUID.randomUUID()).then().statusCode(201);
        JsonPath receipt = upload(dispatcherA, orgA, load, "lumper.pdf", PDF, UUID.randomUUID(), "lumper_receipt").then()
                .statusCode(201).extract().jsonPath();
        assertThat(receipt.getString("documentType")).isEqualTo("lumper_receipt");
        assertThat(receipt.getInt("version")).isEqualTo(1);
        JsonPath second = upload(dispatcherA, orgA, load, "lumper2.png", PNG, UUID.randomUUID(), "lumper_receipt").then()
                .statusCode(201).extract().jsonPath();
        assertThat(second.getInt("version")).isEqualTo(2);
        for (String type : List.of("bol", "rate_confirmation", "scale_ticket", "other_receipt")) {
            upload(dispatcherA, orgA, load, type + ".pdf", PDF, UUID.randomUUID(), type).then().statusCode(201);
        }
        JsonPath listed = as(dispatcherA, orgA).get("/api/v1/loads/" + load + "/documents").then().statusCode(200).extract().jsonPath();
        assertThat(listed.getList("documentType", String.class)).hasSize(7).contains("pod", "lumper_receipt", "bol",
                "rate_confirmation", "scale_ticket", "other_receipt");
        // The POD stays version 1 and the board still shows only PODs.
        JsonPath pods = as(dispatcherA, orgA).get("/api/v1/documents/pods").then().statusCode(200).extract().jsonPath();
        assertThat(pods.getList("documentType", String.class)).containsOnly("pod");
        assertThat(pods.getInt("[0].version")).isEqualTo(1);
        // A flagged receipt is blocked and recorded like a flagged POD: no row.
        byte[] flagged = ("%PDF-1.4\n" + FakeClamd.TEST_SIGNATURE + "\n").getBytes(StandardCharsets.US_ASCII);
        upload(dispatcherA, orgA, load, "bad.pdf", flagged, UUID.randomUUID(), "lumper_receipt").then().statusCode(422);
        assertThat(count("SELECT count(*) FROM fleetops.document WHERE load_id = ? AND document_type = 'lumper_receipt'", load))
                .isEqualTo(2);
        // Another carrier cannot add a receipt to this load.
        upload(dispatcherB, orgB, load, "x.pdf", PDF, UUID.randomUUID(), "lumper_receipt").then().statusCode(404);
        assertThat(quarantined()).isEmpty();
    }

    @Test
    void DOC01_wrongTypesEmptyFilesOversizedFilesAndOtherDocumentTypesAreRefused() throws Exception {
        UUID load = deliveredLoad();
        record Case(String name, byte[] bytes, String type, int status, String code) {
        }
        byte[] tooLarge = new byte[20 * 1024 * 1024 + 1];
        System.arraycopy(PDF, 0, tooLarge, 0, PDF.length);
        for (Case c : List.of(
                new Case("invoice.pdf", "MZ this is a program renamed to .pdf".getBytes(StandardCharsets.US_ASCII), "pod", 400, "file-type"),
                new Case("notes.txt", "plain text".getBytes(StandardCharsets.US_ASCII), "pod", 400, "file-type"),
                new Case("empty.pdf", new byte[0], "pod", 400, "no-file"),
                new Case("big.pdf", tooLarge, "pod", 413, "file-too-large"),
                new Case("heic.pdf", HEIC, "lumper_receipt", 400, "file-type"),
                new Case("invoice.pdf", PDF, "invoice", 400, "invalid-document-type"))) {
            Response refused = given().auth().oauth2(ISSUER.accessToken(dispatcherA)).header(HEADER, orgA.toString())
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .multiPart("file", c.name(), c.bytes(), "application/pdf").multiPart("documentType", c.type())
                    .post("/api/v1/loads/" + load + "/documents");
            assertThat(refused.statusCode()).as(c.name()).isEqualTo(c.status());
            assertThat(refused.jsonPath().getString("code")).as(c.name()).isEqualTo(c.code());
        }
        assertThat(count("SELECT count(*) FROM fleetops.document WHERE load_id = ?", load)).isZero();
        assertThat(quarantined()).isEmpty();
    }

    @Test
    void DOC02_aFileTheScannerFlagsIsBlockedRecordedAndNotStored() throws Exception {
        UUID load = deliveredLoad();
        byte[] flagged = ("%PDF-1.4\n" + FakeClamd.TEST_SIGNATURE + "\n").getBytes(StandardCharsets.US_ASCII);
        Response blocked = upload(dispatcherA, orgA, load, "pod.pdf", flagged, UUID.randomUUID());
        assertThat(blocked.statusCode()).isEqualTo(422);
        assertThat(blocked.jsonPath().getString("code")).isEqualTo("blocked-by-scan");
        assertThat(count("SELECT count(*) FROM fleetops.document WHERE load_id = ?", load)).isZero();
        assertThat(count("SELECT count(*) FROM fleetops.audit_event WHERE action = 'document.blocked' AND target_id = ?", load)).isEqualTo(1);
        assertThat(quarantined()).isEmpty();
        assertThat(storedFiles(load)).isEmpty();
        // Every file is scanned before its type is checked, so a flagged file that isn't a PDF (like the EICAR
        // test file) is blocked and recorded too, not just refused as the wrong type.
        Response alsoBlocked = upload(dispatcherA, orgA, load, "test.txt", FakeClamd.TEST_SIGNATURE.getBytes(StandardCharsets.US_ASCII),
                UUID.randomUUID());
        assertThat(alsoBlocked.jsonPath().getString("code")).isEqualTo("blocked-by-scan");
        assertThat(count("SELECT count(*) FROM fleetops.audit_event WHERE action = 'document.blocked' AND target_id = ?", load)).isEqualTo(2);
    }

    @Test
    void DOC02_withoutAWorkingScannerNothingIsStored() throws Exception {
        UUID load = deliveredLoad();
        FakeClamd.down = true;
        Response refused = upload(dispatcherA, orgA, load, "pod.pdf", PDF, UUID.randomUUID());
        assertThat(refused.statusCode()).isEqualTo(503);
        assertThat(refused.jsonPath().getString("code")).isEqualTo("scanner-unavailable");
        assertThat(count("SELECT count(*) FROM fleetops.document WHERE load_id = ?", load)).isZero();
        assertThat(quarantined()).isEmpty();
    }

    @Test
    void DOC05_aPodIsForADeliveredLoad() throws Exception {
        UUID load = load();
        Response refused = upload(dispatcherA, orgA, load, "pod.pdf", PDF, UUID.randomUUID());
        assertThat(refused.statusCode()).isEqualTo(409);
        assertThat(refused.jsonPath().getString("code")).isEqualTo("not-delivered");
        assertThat(quarantined()).isEmpty();
    }

    @Test
    void CR14_sendingTheSameFileTwiceWithOneKeyStoresOneVersion() throws Exception {
        UUID load = deliveredLoad();
        UUID key = UUID.randomUUID();
        String first = upload(dispatcherA, orgA, load, "pod.pdf", PDF, key).then().statusCode(201).extract().path("documentId");
        Response replay = upload(dispatcherA, orgA, load, "pod.pdf", PDF, key);
        assertThat(replay.statusCode()).isEqualTo(201);
        assertThat(replay.header("Idempotent-Replay")).isEqualTo("true");
        assertThat(replay.jsonPath().getString("documentId")).isEqualTo(first);
        // Another file with the same key is a different request.
        assertThat(upload(dispatcherA, orgA, load, "pod.png", PNG, key).statusCode()).isEqualTo(422);
        assertThat(count("SELECT count(*) FROM fleetops.document WHERE load_id = ?", load)).isEqualTo(1);
        assertThat(quarantined()).isEmpty();
    }

    @Test
    void SEC06_anotherCompanyCannotAddSeeOrDownloadAPod() throws Exception {
        UUID load = deliveredLoad();
        String document = upload(dispatcherA, orgA, load, "pod.pdf", PDF, UUID.randomUUID()).then().statusCode(201).extract().path("documentId");
        assertThat(upload(dispatcherB, orgB, load, "pod.pdf", PDF, UUID.randomUUID()).statusCode()).isEqualTo(404);
        assertThat(as(dispatcherB, orgB).get("/api/v1/loads/" + load + "/documents").statusCode()).isEqualTo(404);
        assertThat(as(dispatcherB, orgB).get("/api/v1/loads/" + load + "/documents/" + document + "/content").statusCode()).isEqualTo(404);
        assertThat(as(dispatcherB, orgB).get("/api/v1/documents/pods").jsonPath().getList("$")).isEmpty();
        assertThat(count("SELECT count(*) FROM fleetops.document WHERE load_id = ?", load)).isEqualTo(1);
    }

    @Test
    void DOC01_viewOnlyRolesDownloadButCannotUpload() throws Exception {
        String support = "auth0|doc-support-" + shortId();
        member(orgA, person(support), "support");
        UUID load = deliveredLoad();
        String document = upload(dispatcherA, orgA, load, "pod.pdf", PDF, UUID.randomUUID()).then().statusCode(201).extract().path("documentId");
        assertThat(upload(support, orgA, load, "pod.pdf", PDF, UUID.randomUUID()).statusCode()).isEqualTo(403);
        assertThat(as(support, orgA).get("/api/v1/loads/" + load + "/documents/" + document + "/content").statusCode()).isEqualTo(200);
    }

    @Test
    void DOC04_accountingUploadsReceiptsWithoutDispatchPermissions() throws Exception {
        String accounting = "auth0|doc-acc-" + shortId();
        member(orgA, person(accounting), "accounting");
        String accountingB = "auth0|doc-accb-" + shortId();
        member(orgB, person(accountingB), "accounting");
        UUID load = deliveredLoad();
        JsonPath receipt = receipt(accounting, orgA, load, "lumper.pdf", PDF, UUID.randomUUID(), "lumper_receipt").then().statusCode(201)
                .extract().jsonPath();
        assertThat(receipt.getString("documentType")).isEqualTo("lumper_receipt");
        assertThat(receipt.getInt("version")).isEqualTo(1);
        receipt(accounting, orgA, load, "scale.png", PNG, UUID.randomUUID(), "scale_ticket").then().statusCode(201);
        // Dispatch documents stay with dispatch: not through the receipts upload, and accounting can't use the dispatch upload.
        // Rate confirmations too (founder, #152), each upload a new version.
        JsonPath rate = receipt(accounting, orgA, load, "rate.pdf", PDF, UUID.randomUUID(), "rate_confirmation").then().statusCode(201)
                .extract().jsonPath();
        assertThat(rate.getInt("version")).isEqualTo(1);
        assertThat(receipt(accounting, orgA, load, "rate2.pdf", PDF, UUID.randomUUID(), "rate_confirmation").then().statusCode(201)
                .extract().<Integer>path("version")).isEqualTo(2);
        for (String type : List.of("pod", "bol")) {
            assertThat(receipt(accounting, orgA, load, type + ".pdf", PDF, UUID.randomUUID(), type).then().statusCode(400)
                    .extract().<String>path("code")).as(type).isEqualTo("invalid-document-type");
        }
        assertThat(upload(accounting, orgA, load, "lumper.pdf", PDF, UUID.randomUUID(), "lumper_receipt").statusCode()).isEqualTo(403);
        // Dispatchers keep their own upload; the receipts upload needs documents.upload_receipts.
        assertThat(receipt(dispatcherA, orgA, load, "lumper.pdf", PDF, UUID.randomUUID(), "lumper_receipt").statusCode()).isEqualTo(403);
        // A flagged receipt is blocked and recorded, not stored; another company's accounting can't add one.
        byte[] flagged = ("%PDF-1.4\n" + FakeClamd.TEST_SIGNATURE + "\n").getBytes(StandardCharsets.US_ASCII);
        receipt(accounting, orgA, load, "bad.pdf", flagged, UUID.randomUUID(), "other_receipt").then().statusCode(422);
        receipt(accountingB, orgB, load, "x.pdf", PDF, UUID.randomUUID(), "lumper_receipt").then().statusCode(404);
        assertThat(count("SELECT count(*) FROM fleetops.document WHERE load_id = ? AND document_type <> 'pod'", load)).isEqualTo(4);
        assertThat(count("SELECT count(*) FROM fleetops.audit_event WHERE action = 'document.uploaded' AND organization_id = ?", orgA))
                .isGreaterThanOrEqualTo(2);
        assertThat(quarantined()).isEmpty();
    }

    @Test
    void DOC04_eachVersionKeepsWhoUploadedItEvenAfterThatPersonLeaves() throws Exception {
        String second = "auth0|doc-a2-" + shortId();
        UUID secondUser = person(second);
        admin("UPDATE fleetops.user_account SET display_name = 'Synthetic Dispatcher Two' WHERE id = ?", secondUser);
        UUID secondMembership = member(orgA, secondUser, "dispatcher");
        UUID load = deliveredLoad();
        upload(dispatcherA, orgA, load, "pod-v1.pdf", PDF, UUID.randomUUID()).then().statusCode(201);
        upload(second, orgA, load, "pod-v2.pdf", PDF, UUID.randomUUID()).then().statusCode(201);

        JsonPath listed = as(dispatcherA, orgA).get("/api/v1/loads/" + load + "/documents").then().statusCode(200).extract().jsonPath();
        assertThat(listed.getList("version", Integer.class)).containsExactly(2, 1);
        assertThat(listed.getString("[0].uploadedBy.membershipId")).isEqualTo(secondMembership.toString());
        assertThat(listed.getString("[0].uploadedBy.displayName")).isEqualTo("Synthetic Dispatcher Two");
        assertThat(listed.getBoolean("[0].uploadedBy.active")).isTrue();
        // The replacement did not move its uploader onto the first version.
        assertThat(listed.getString("[1].uploadedBy.membershipId")).isEqualTo(ownerMembershipA.toString());
        assertThat(listed.getString("[1].uploadedBy.displayName")).isEqualTo("Synthetic Person");

        // The second dispatcher leaves the company: version 2 still points to their membership, marked as no longer
        // active. Their account (name) is no longer readable under row-level security (self_or_member), so no name.
        admin("UPDATE fleetops.membership SET status = 'removed' WHERE id = ?", secondMembership);
        JsonPath after = as(dispatcherA, orgA).get("/api/v1/loads/" + load + "/documents").then().statusCode(200).extract().jsonPath();
        assertThat(after.getString("[0].uploadedBy.membershipId")).isEqualTo(secondMembership.toString());
        assertThat(after.getString("[0].uploadedBy.displayName")).isNull();
        assertThat(after.getBoolean("[0].uploadedBy.active")).isFalse();
        assertThat(after.getBoolean("[1].uploadedBy.active")).isTrue();
        // The latest-POD list names the same person; another company still sees nothing of the load.
        JsonPath pods = as(dispatcherA, orgA).get("/api/v1/documents/pods").then().statusCode(200).extract().jsonPath();
        assertThat(pods.getString("[0].uploadedBy.membershipId")).isEqualTo(secondMembership.toString());
        as(dispatcherB, orgB).get("/api/v1/loads/" + load + "/documents").then().statusCode(404);
        assertThat(as(dispatcherB, orgB).get("/api/v1/documents/pods").then().statusCode(200).extract().jsonPath()
                .getList("uploadedBy.membershipId", String.class)).doesNotContain(secondMembership.toString(), ownerMembershipA.toString());
    }

    // ---- helpers -----------------------------------------------------------------------------

    private Response receipt(String subject, UUID organization, UUID load, String name, byte[] bytes, UUID key, String type) {
        return as(subject, organization).header("Idempotency-Key", key.toString())
                .multiPart("file", name, bytes, "application/octet-stream").multiPart("documentType", type)
                .post("/api/v1/loads/" + load + "/receipts");
    }

    private Response upload(String subject, UUID organization, UUID load, String name, byte[] bytes, UUID key) {
        return upload(subject, organization, load, name, bytes, key, "pod");
    }

    private Response upload(String subject, UUID organization, UUID load, String name, byte[] bytes, UUID key, String type) {
        return as(subject, organization).header("Idempotency-Key", key.toString())
                .multiPart("file", name, bytes, "application/octet-stream").multiPart("documentType", type)
                .post("/api/v1/loads/" + load + "/documents");
    }

    private static io.restassured.specification.RequestSpecification as(String subject, UUID organization) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, organization.toString());
    }

    private static List<Path> quarantined() throws IOException {
        Path quarantine = DOCUMENTS.resolve("quarantine");
        if (!Files.exists(quarantine)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(quarantine)) {
            return files.toList();
        }
    }

    private List<Path> storedFiles(UUID load) throws IOException {
        Path folder = DOCUMENTS.resolve("store").resolve(orgA.toString()).resolve(load.toString());
        if (!Files.exists(folder)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(folder)) {
            return files.toList();
        }
    }

    /** A delivered load of A (status set step by step, as the transition table allows). */
    private UUID deliveredLoad() throws SQLException {
        UUID load = load();
        for (String step : new String[] {"dispatched", "in_transit", "delivered"}) {
            admin("UPDATE fleetops.freight_load SET status = ? WHERE id = ?", step, load);
        }
        return load;
    }

    /** A planned synthetic load of A with two stops, made in one statement. */
    private UUID load() throws SQLException {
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
            s.setString(2, "DOC-" + shortId());
            s.setObject(3, ownerMembershipA);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getObject(1, UUID.class);
            }
        }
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

    private static UUID organization() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "doc-" + shortId());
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

    private static Path temporaryFolder() {
        try {
            return Files.createTempDirectory("fleetops-documents-test");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
