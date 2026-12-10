package ca.fleetops.dispatch;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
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

import ca.fleetops.testsupport.PostgresIntegrationTest;
import ca.fleetops.testsupport.TestIssuer;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;

/**
 * WF-02 (#87; DSP-03, DSP-04, K-08, CR-14) through the HTTP API with real PostgreSQL: a dispatcher assigns a
 * driver and a truck to a planned load; overlaps are refused with a reason, also when two saves race;
 * touching windows are fine; repeating a save creates one assignment; another company can't see or use any
 * of it. The organizations use America/Edmonton unless a test says otherwise. Synthetic data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AssignmentApiTest extends PostgresIntegrationTest {

    private static final TestIssuer ISSUER = new TestIssuer();
    private static final String HEADER = "FleetOps-Organization";
    private static final String DAY = "2027-05-04";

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
    private String dispatcherA;
    private String dispatcherB;

    @BeforeEach
    void twoSyntheticCarriers() throws SQLException {
        RestAssured.port = port;
        orgA = organization();
        orgB = organization();
        dispatcherA = "auth0|wf02-a-" + shortId();
        dispatcherB = "auth0|wf02-b-" + shortId();
        member(orgA, person(dispatcherA), "dispatcher");
        member(orgB, person(dispatcherB), "dispatcher");
    }

    @Test
    void DSP04_dispatcherAssignsADriverAndATruckAndTheLoadStaysPlanned() throws SQLException {
        UUID driver = driver(orgA, "Synthetic Driver A");
        UUID truck = truck(orgA, "S-101");
        String load = load(dispatcherA, orgA, "SYN-ASSIGN");
        Response assigned = assign(dispatcherA, orgA, load, UUID.randomUUID(), driver, truck, "10:00", "14:00");
        assertThat(assigned.statusCode()).isEqualTo(201);
        JsonPath body = assigned.jsonPath();
        assertThat(body.getString("status")).isEqualTo("planned");
        assertThat(body.getString("assignment.status")).isEqualTo("reserved");
        assertThat(body.getString("assignment.driverName")).isEqualTo("Synthetic Driver A");
        assertThat(body.getString("assignment.truckUnitNumber")).isEqualTo("S-101");
        assertThat(body.getString("assignment.timeZone")).isEqualTo("America/Edmonton");
        // The board shows the same.
        JsonPath board = board(dispatcherA, orgA);
        assertThat(board.getString("find { it.loadId == '" + load + "' }.assignment.truckUnitNumber")).isEqualTo("S-101");
        assertThat(count("SELECT count(*) FROM fleetops.resource_booking WHERE organization_id = ? AND status = 'active'", orgA))
                .isEqualTo(2);
    }

    @Test
    void DSP04_anOverlappingAssignmentIsRefusedWithAPlainReason() throws SQLException {
        UUID truck = truck(orgA, "S-201");
        assign(dispatcherA, orgA, load(dispatcherA, orgA, "SYN-FIRST"), UUID.randomUUID(), driver(orgA, "Synthetic Driver A"),
                truck, "10:00", "14:00").then().statusCode(201);
        Response refused = assign(dispatcherA, orgA, load(dispatcherA, orgA, "SYN-SECOND"), UUID.randomUUID(),
                driver(orgA, "Synthetic Driver B"), truck, "13:00", "15:00");
        assertThat(refused.statusCode()).isEqualTo(409);
        assertThat(refused.jsonPath().getString("code")).isEqualTo("resource-unavailable");
        assertThat(refused.jsonPath().getString("detail")).contains("Truck S-201 is already assigned to SYN-FIRST");
        assertThat(count("SELECT count(*) FROM fleetops.load_assignment WHERE organization_id = ?", orgA)).isEqualTo(1);
    }

    @Test
    void DSP04_backToBackWindowsBothSucceed() {
        UUID driver = driver(orgA, "Synthetic Driver A");
        UUID truck = truck(orgA, "S-301");
        assertThat(assign(dispatcherA, orgA, load(dispatcherA, orgA, "SYN-AM"), UUID.randomUUID(), driver, truck, "10:00", "12:00")
                .statusCode()).isEqualTo(201);
        assertThat(assign(dispatcherA, orgA, load(dispatcherA, orgA, "SYN-PM"), UUID.randomUUID(), driver, truck, "12:00", "14:00")
                .statusCode()).isEqualTo(201);
    }

    @Test
    void DSP03_aTruckOutOfServiceInTheWindowCannotBeAssigned() throws SQLException {
        UUID truck = truck(orgA, "S-401");
        admin("""
                INSERT INTO fleetops.resource_booking (organization_id, booking_type, truck_id, window_range)
                VALUES (?, 'out_of_service', ?, tstzrange('2027-05-04 08:00 America/Edmonton', '2027-05-04 12:00 America/Edmonton', '[)'))""",
                orgA, truck);
        JsonPath free = availability(dispatcherA, orgA, "11:00", "13:00");
        assertThat(free.getString("trucks.find { it.name == 'S-401' }.status")).isEqualTo("out_of_service");
        assertThat(free.getString("trucks.find { it.name == 'S-401' }.reason")).startsWith("Out of service, May 4, 08:00–12:00");
        Response refused = assign(dispatcherA, orgA, load(dispatcherA, orgA, "SYN-OOS"), UUID.randomUUID(),
                driver(orgA, "Synthetic Driver A"), truck, "11:00", "13:00");
        assertThat(refused.statusCode()).isEqualTo(409);
        assertThat(refused.jsonPath().getString("detail")).contains("Truck S-401 is out of service");
        // After the window, the truck is free.
        assertThat(availability(dispatcherA, orgA, "12:00", "14:00").getString("trucks.find { it.name == 'S-401' }.status"))
                .isEqualTo("available");
    }

    @Test
    void DSP04_twoSimultaneousOverlappingSavesForOneTruckExactlyOneSucceeds() throws Exception {
        UUID truck = truck(orgA, "S-501");
        UUID driver1 = driver(orgA, "Synthetic Driver A");
        UUID driver2 = driver(orgA, "Synthetic Driver B");
        String load1 = load(dispatcherA, orgA, "SYN-RACE-1");
        String load2 = load(dispatcherA, orgA, "SYN-RACE-2");
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Response>> results = new ArrayList<>();
            for (Callable<Response> save : List.<Callable<Response>>of(
                    () -> { go.await(); return assign(dispatcherA, orgA, load1, UUID.randomUUID(), driver1, truck, "10:00", "14:00"); },
                    () -> { go.await(); return assign(dispatcherA, orgA, load2, UUID.randomUUID(), driver2, truck, "11:00", "15:00"); })) {
                results.add(pool.submit(save));
            }
            go.countDown();
            List<Integer> statuses = new ArrayList<>();
            Response refused = null;
            for (Future<Response> f : results) {
                Response r = f.get(30, TimeUnit.SECONDS);
                statuses.add(r.statusCode());
                if (r.statusCode() == 409) {
                    refused = r;
                }
            }
            assertThat(statuses).containsExactlyInAnyOrder(201, 409);
            assertThat(refused.jsonPath().getString("code")).isEqualTo("resource-unavailable");
            assertThat(refused.jsonPath().getString("detail")).contains("Truck S-501");
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("SELECT count(*) FROM fleetops.load_assignment WHERE organization_id = ?", orgA)).isEqualTo(1);
    }

    @Test
    void CR14_repeatingTheSameSaveCreatesOneAssignment() throws SQLException {
        UUID key = UUID.randomUUID();
        UUID driver = driver(orgA, "Synthetic Driver A");
        UUID truck = truck(orgA, "S-601");
        String load = load(dispatcherA, orgA, "SYN-AGAIN");
        Response first = assign(dispatcherA, orgA, load, key, driver, truck, "10:00", "14:00");
        Response again = assign(dispatcherA, orgA, load, key, driver, truck, "10:00", "14:00");
        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(again.statusCode()).isEqualTo(201);
        assertThat(again.header("Idempotent-Replay")).isEqualTo("true");
        assertThat(count("SELECT count(*) FROM fleetops.load_assignment WHERE organization_id = ?", orgA)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM fleetops.resource_booking WHERE organization_id = ?", orgA)).isEqualTo(2);
    }

    @Test
    void DSP04_aLoadKeepsOneAssignment() {
        String load = load(dispatcherA, orgA, "SYN-ONCE");
        assign(dispatcherA, orgA, load, UUID.randomUUID(), driver(orgA, "Synthetic Driver A"), truck(orgA, "S-701"), "10:00", "14:00")
                .then().statusCode(201);
        Response second = assign(dispatcherA, orgA, load, UUID.randomUUID(), driver(orgA, "Synthetic Driver B"),
                truck(orgA, "S-702"), "16:00", "18:00");
        assertThat(second.statusCode()).isEqualTo(409);
        assertThat(second.jsonPath().getString("code")).isEqualTo("already-assigned");
    }

    @Test
    void SEC06_anotherCompanyCannotSeeOrUseAnotherCompanysAssignments() throws SQLException {
        UUID driverA = driver(orgA, "Synthetic Driver A");
        UUID truckA = truck(orgA, "S-801");
        String loadA = load(dispatcherA, orgA, "SYN-A-ONLY");
        assign(dispatcherA, orgA, loadA, UUID.randomUUID(), driverA, truckA, "10:00", "14:00").then().statusCode(201);

        // B can't assign A's load, even with A's own driver and truck: not found.
        assertThat(assign(dispatcherB, orgB, loadA, UUID.randomUUID(), driverA, truckA, "16:00", "18:00").statusCode()).isEqualTo(404);
        // B can't put A's driver and truck on B's own load.
        Response foreign = assign(dispatcherB, orgB, load(dispatcherB, orgB, "SYN-B"), UUID.randomUUID(), driverA, truckA, "16:00", "18:00");
        assertThat(foreign.statusCode()).isEqualTo(400);
        assertThat(foreign.jsonPath().getString("code")).isEqualTo("invalid-resource");
        // B sees none of A's drivers, trucks or assignments.
        JsonPath free = availability(dispatcherB, orgB, "09:00", "18:00");
        assertThat(free.getList("drivers")).isEmpty();
        assertThat(free.getList("trucks")).isEmpty();
        assertThat(board(dispatcherB, orgB).getList("orderReference", String.class)).doesNotContain("SYN-A-ONLY");
        assertThat(count("SELECT count(*) FROM fleetops.resource_booking WHERE organization_id = ?", orgB)).isZero();
    }

    @Test
    void DSP04_availabilityShowsBusyResourcesWithTheirLoadAndTheZone() {
        UUID driver = driver(orgA, "Synthetic Driver A");
        truck(orgA, "S-901");
        assign(dispatcherA, orgA, load(dispatcherA, orgA, "SYN-BUSY"), UUID.randomUUID(), driver, truck(orgA, "S-902"),
                "10:00", "14:00").then().statusCode(201);
        JsonPath free = availability(dispatcherA, orgA, "12:00", "16:00");
        assertThat(free.getString("timeZone")).isEqualTo("America/Edmonton");
        assertThat(free.getString("drivers.find { it.name == 'Synthetic Driver A' }.status")).isEqualTo("busy");
        assertThat(free.getString("drivers.find { it.name == 'Synthetic Driver A' }.reason"))
                .startsWith("Assigned to SYN-BUSY, May 4, 10:00–14:00 ");
        assertThat(free.getString("trucks.find { it.name == 'S-901' }.status")).isEqualTo("available");
        assertThat(free.getString("trucks.find { it.name == 'S-902' }.status")).isEqualTo("busy");
    }

    @Test
    void DSP04_viewOnlyRolesSeeAvailabilityButCannotAssign() throws SQLException {
        String support = "auth0|wf02-support-" + shortId();
        member(orgA, person(support), "support");
        String load = load(dispatcherA, orgA, "SYN-VIEW");
        assertThat(availability(support, orgA, "10:00", "14:00").getString("timeZone")).isEqualTo("America/Edmonton");
        assertThat(assign(support, orgA, load, UUID.randomUUID(), driver(orgA, "Synthetic Driver A"), truck(orgA, "S-1001"),
                "10:00", "14:00").statusCode()).isEqualTo(403);
        assertThat(count("SELECT count(*) FROM fleetops.load_assignment WHERE organization_id = ?", orgA)).isZero();
    }

    @Test
    void UX06_windowsAreEnteredInTheOrganizationsTimeZone() throws SQLException {
        admin("UPDATE fleetops.organization SET time_zone = 'America/Toronto' WHERE id = ?", orgA);
        String load = load(dispatcherA, orgA, "SYN-TORONTO");
        Response assigned = assign(dispatcherA, orgA, load, UUID.randomUUID(), driver(orgA, "Synthetic Driver A"),
                truck(orgA, "S-1101"), "10:00", "14:00");
        assertThat(assigned.statusCode()).isEqualTo(201);
        // 2027-05-04 is daylight time in Toronto (-04:00): 10:00 local is 14:00 UTC.
        assertThat(assigned.jsonPath().getString("assignment.start")).startsWith("2027-05-04T14:00");
        assertThat(assigned.jsonPath().getString("assignment.timeZone")).isEqualTo("America/Toronto");
        // A time skipped by the spring clock change is refused with its own code.
        Response skipped = given().auth().oauth2(ISSUER.accessToken(dispatcherA)).header(HEADER, orgA.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("driverId", driver(orgA, "Synthetic Driver B").toString(), "truckId", truck(orgA, "S-1102").toString(),
                        "start", "2027-03-14T02:30", "end", "2027-03-14T06:00"))
                .post("/api/v1/loads/" + load(dispatcherA, orgA, "SYN-SKIP") + "/assignment");
        assertThat(skipped.statusCode()).isEqualTo(400);
        assertThat(skipped.jsonPath().getString("code")).isEqualTo("time-skipped");
    }

    /**
     * #89: Alberta Time (ABT) is UTC-06:00 all year since November 2026. An Edmonton window entered as
     * 10:00-14:00 comes back as 10:00-14:00 with its offset, from the same rules that read it, on the save
     * answer and on the board.
     */
    @Test
    void UX06_anEdmontonWindowAfterTheAlbertaChangeComesBackAsEntered() {
        String load = load(dispatcherA, orgA, "SYN-ABT");
        Response assigned = given().auth().oauth2(ISSUER.accessToken(dispatcherA)).header(HEADER, orgA.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("driverId", driver(orgA, "Synthetic Driver A").toString(), "truckId", truck(orgA, "S-1201").toString(),
                        "start", "2026-12-16T10:00", "end", "2026-12-16T14:00"))
                .post("/api/v1/loads/" + load + "/assignment");
        assertThat(assigned.statusCode()).isEqualTo(201);
        for (JsonPath assignment : List.of(assigned.jsonPath().setRootPath("assignment"),
                board(dispatcherA, orgA).setRootPath("find { it.loadId == '" + load + "' }.assignment"))) {
            assertThat(assignment.getString("start")).isEqualTo("2026-12-16T16:00:00Z");
            assertThat(assignment.getString("startLocal")).isEqualTo("2026-12-16T10:00");
            assertThat(assignment.getString("endLocal")).isEqualTo("2026-12-16T14:00");
            assertThat(assignment.getString("startOffset")).isEqualTo("-06:00");
            assertThat(assignment.getString("window")).isEqualTo("Dec 16, 10:00–14:00 (UTC-06:00)");
        }
    }

    // ---- helpers -----------------------------------------------------------------------------

    private Response assign(String subject, UUID organization, String loadId, UUID key, UUID driver, UUID truck,
            String from, String to) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, organization.toString())
                .header("Idempotency-Key", key.toString()).contentType(ContentType.JSON)
                .body(Map.of("driverId", driver.toString(), "truckId", truck.toString(),
                        "start", DAY + "T" + from, "end", DAY + "T" + to))
                .post("/api/v1/loads/" + loadId + "/assignment");
    }

    private JsonPath availability(String subject, UUID organization, String from, String to) {
        Response response = given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, organization.toString())
                .queryParam("start", DAY + "T" + from).queryParam("end", DAY + "T" + to)
                .get("/api/v1/resources/availability");
        assertThat(response.statusCode()).isEqualTo(200);
        return response.jsonPath();
    }

    private JsonPath board(String subject, UUID organization) {
        Response response = given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, organization.toString())
                .get("/api/v1/loads");
        assertThat(response.statusCode()).isEqualTo(200);
        return response.jsonPath();
    }

    /** A planned load (through the WF-01 command), returning its id. */
    private String load(String subject, UUID organization, String reference) {
        Response created = given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, organization.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("reference", reference, "stops", List.of(
                        Map.of("type", "pickup", "locationLabel", "Synthetic yard"),
                        Map.of("type", "delivery", "locationLabel", "Synthetic dock"))))
                .post("/api/v1/orders");
        assertThat(created.statusCode()).isEqualTo(201);
        return created.jsonPath().getString("loadId");
    }

    private static UUID driver(UUID organization, String name) {
        UUID id = UUID.randomUUID();
        uncheckedAdmin("INSERT INTO fleetops.driver (id, organization_id, display_name) VALUES (?, ?, ?)", id, organization, name);
        return id;
    }

    private static UUID truck(UUID organization, String unit) {
        UUID id = UUID.randomUUID();
        uncheckedAdmin("INSERT INTO fleetops.truck (id, organization_id, unit_number) VALUES (?, ?, ?)", id, organization, unit);
        return id;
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
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "as-" + shortId());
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

    private static void uncheckedAdmin(String sql, Object... params) {
        try {
            admin(sql, params);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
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
