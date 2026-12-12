package ca.fleetops.dispatch;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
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
 * WF-03 slice A (#91; DSP-05 via CR-29, DSP-10 office side, CR-14, CR-15) through the HTTP API with real
 * PostgreSQL: dispatch an assigned load, record arrival and departure at each stop, and see the load go
 * planned, dispatched, in transit, delivered. Invalid jumps are refused; repeats are idempotent; another
 * company can't see or change anything. Synthetic data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DeliveryApiTest extends PostgresIntegrationTest {

    private static final TestIssuer ISSUER = new TestIssuer();
    private static final String HEADER = "FleetOps-Organization";
    private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");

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
        dispatcherA = "auth0|wf03-a-" + shortId();
        dispatcherB = "auth0|wf03-b-" + shortId();
        member(orgA, person(dispatcherA), "dispatcher");
        member(orgB, person(dispatcherB), "dispatcher");
    }

    @Test
    void DSP05_anAssignedLoadGoesFromPlannedToDeliveredThroughItsStopEvents() throws SQLException {
        String load = assignedLoad("SYN-DELIVER");
        JsonPath dispatched = dispatch(dispatcherA, orgA, load, UUID.randomUUID()).then().statusCode(200).extract().jsonPath();
        assertThat(dispatched.getString("status")).isEqualTo("dispatched");
        assertThat(dispatched.getString("assignment.status")).isEqualTo("active");
        assertThat(dispatched.getString("nextEvent.eventType")).isEqualTo("arrived");
        assertThat(dispatched.getInt("nextEvent.sequence")).isEqualTo(1);
        List<String> stops = dispatched.getList("stops.stopId", String.class);

        String[][] steps = {
            {stops.get(0), "arrived", "6", "dispatched"},
            {stops.get(0), "departed", "5", "in_transit"},
            {stops.get(1), "arrived", "2", "in_transit"},
            {stops.get(1), "departed", "1", "delivered"},
        };
        JsonPath last = null;
        for (String[] step : steps) {
            Response recorded = event(dispatcherA, orgA, load, step[0], step[1], hoursAgo(Integer.parseInt(step[2])), UUID.randomUUID());
            assertThat(recorded.statusCode()).as("%s at %s", step[1], step[0]).isEqualTo(201);
            last = recorded.jsonPath();
            assertThat(last.getString("status")).as("after %s", step[1]).isEqualTo(step[3]);
        }
        assertThat(last.getString("nextEvent")).isNull();
        assertThat(last.getString("stops[0].arrived")).endsWith("(UTC-06:00)");
        assertThat(last.getString("stops[1].departed")).isNotNull();
        // #95: until the release rule is decided (#94), the assignment and its bookings stay as they were, and
        // the board can say until when the driver and truck are held.
        assertThat(last.getString("assignment.status")).isEqualTo("active");
        assertThat(last.getString("assignment.heldUntil")).isEqualTo("May 4, 14:00 (UTC-06:00)");
        // Every status change is in the history, in order, with who did it.
        assertThat(texts("SELECT from_status || '>' || to_status || ':' || (changed_by_user IS NOT NULL) FROM fleetops.load_transition "
                + "WHERE load_id = ?::uuid ORDER BY changed_at, to_status", load))
                .containsExactly("planned>dispatched:true", "dispatched>in_transit:true", "in_transit>delivered:true");
    }

    @Test
    void DSP10_anEventOutsideTheAssignmentWindowIsSavedAndFlagged() {
        // The window in assignedLoad is in May 2027, so events from today are before it.
        String early = assignedLoad("SYN-EARLY");
        String earlyStop = dispatch(dispatcherA, orgA, early, UUID.randomUUID()).then().statusCode(200).extract().path("stops[0].stopId");
        JsonPath flagged = event(dispatcherA, orgA, early, earlyStop, "arrived", hoursAgo(1), UUID.randomUUID())
                .then().statusCode(201).extract().jsonPath();
        assertThat(flagged.getBoolean("stops[0].arrivedOutsideWindow")).isTrue();
        assertThat(flagged.getBoolean("stops[0].departedOutsideWindow")).isFalse();

        // A window around now: the same event is inside it.
        String onTime = assignedLoad("SYN-ONTIME", hoursAgo(3), LocalDateTime.now(ZoneId.of("America/Edmonton")).plusHours(3).format(LOCAL));
        String onTimeStop = dispatch(dispatcherA, orgA, onTime, UUID.randomUUID()).then().statusCode(200).extract().path("stops[0].stopId");
        JsonPath inside = event(dispatcherA, orgA, onTime, onTimeStop, "arrived", hoursAgo(1), UUID.randomUUID())
                .then().statusCode(201).extract().jsonPath();
        assertThat(inside.getBoolean("stops[0].arrivedOutsideWindow")).isFalse();
    }

    @Test
    void DSP10_theNextEventSuggestsTheCurrentTimeInTheOrganizationsZone() {
        String load = assignedLoad("SYN-NOW");
        JsonPath dispatched = dispatch(dispatcherA, orgA, load, UUID.randomUUID()).then().statusCode(200).extract().jsonPath();
        LocalDateTime suggested = LocalDateTime.parse(dispatched.getString("nextEvent.suggestedLocal"), LOCAL);
        LocalDateTime now = LocalDateTime.now(ZoneId.of("America/Edmonton"));
        assertThat(suggested).isBetween(now.minusMinutes(2), now.plusMinutes(1));
        // Saving the suggestion as it is works.
        event(dispatcherA, orgA, load, dispatched.getString("nextEvent.stopId"), "arrived", dispatched.getString("nextEvent.suggestedLocal"),
                UUID.randomUUID()).then().statusCode(201);
    }

    @Test
    void CR14_recordingTheSameEventTwiceWithOneKeyStoresOneEvent() {
        String load = assignedLoad("SYN-RETRY");
        String stop = dispatch(dispatcherA, orgA, load, UUID.randomUUID()).then().statusCode(200).extract().path("stops[0].stopId");
        UUID key = UUID.randomUUID();
        String when = hoursAgo(1);
        Response first = event(dispatcherA, orgA, load, stop, "arrived", when, key);
        Response retry = event(dispatcherA, orgA, load, stop, "arrived", when, key);
        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(retry.statusCode()).isEqualTo(201);
        assertThat(retry.header("Idempotent-Replay")).isEqualTo("true");
        assertThat(retry.jsonPath().getString("stops[0].arrived")).isEqualTo(first.jsonPath().getString("stops[0].arrived"));
        assertThat(texts("SELECT count(*)::text FROM fleetops.stop_event WHERE load_id = ?::uuid", load)).containsExactly("1");
        assertThat(texts("SELECT count(*)::text FROM fleetops.audit_event WHERE action = 'stop_event.recorded' AND target_id IN "
                + "(SELECT id FROM fleetops.stop_event WHERE load_id = ?::uuid)", load)).containsExactly("1");
    }

    @Test
    void DSP10_theSameFinalDepartureSentTwiceAtOnceGivesOneOutcome() throws Exception {
        String load = assignedLoad("SYN-DOUBLE");
        List<String> stops = dispatch(dispatcherA, orgA, load, UUID.randomUUID()).then().statusCode(200).extract().path("stops.stopId");
        event(dispatcherA, orgA, load, stops.get(0), "arrived", hoursAgo(4), UUID.randomUUID()).then().statusCode(201);
        event(dispatcherA, orgA, load, stops.get(0), "departed", hoursAgo(3), UUID.randomUUID()).then().statusCode(201);
        event(dispatcherA, orgA, load, stops.get(1), "arrived", hoursAgo(2), UUID.randomUUID()).then().statusCode(201);
        String when = hoursAgo(1);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Response>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                Callable<Response> send = () -> {
                    go.await();
                    return event(dispatcherA, orgA, load, stops.get(1), "departed", when, UUID.randomUUID());
                };
                results.add(pool.submit(send));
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
            // The second request waits for the load's lock, then finds the load already delivered.
            assertThat(refused.jsonPath().getString("code")).isEqualTo("invalid-transition");
            assertThat(refused.jsonPath().getString("detail")).isEqualTo("This load is already delivered.");
        } finally {
            pool.shutdownNow();
        }
        assertThat(texts("SELECT count(*)::text FROM fleetops.stop_event WHERE load_id = ?::uuid AND event_type = 'departed'", load))
                .containsExactly("2");
        assertThat(texts("SELECT count(*)::text FROM fleetops.load_transition WHERE load_id = ?::uuid AND to_status = 'delivered'", load))
                .containsExactly("1");
    }

    @Test
    void DSP05_aLoadWithoutAnAssignmentCannotBeDispatched() {
        String load = load(dispatcherA, orgA, "SYN-UNASSIGNED");
        Response refused = dispatch(dispatcherA, orgA, load, UUID.randomUUID());
        assertThat(refused.statusCode()).isEqualTo(409);
        assertThat(refused.jsonPath().getString("code")).isEqualTo("not-assigned");
    }

    @Test
    void CR14_dispatchingTwiceWithTheSameKeyIsOneDispatchAndANewKeyIsRefused() throws SQLException {
        String load = assignedLoad("SYN-TWICE");
        UUID key = UUID.randomUUID();
        assertThat(dispatch(dispatcherA, orgA, load, key).statusCode()).isEqualTo(200);
        Response replay = dispatch(dispatcherA, orgA, load, key);
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(replay.header("Idempotent-Replay")).isEqualTo("true");
        Response again = dispatch(dispatcherA, orgA, load, UUID.randomUUID());
        assertThat(again.statusCode()).isEqualTo(409);
        assertThat(again.jsonPath().getString("code")).isEqualTo("invalid-transition");
        assertThat(again.jsonPath().getString("detail")).isEqualTo("This load is already dispatched.");
        assertThat(texts("SELECT to_status FROM fleetops.load_transition WHERE load_id = ?::uuid", load)).containsExactly("dispatched");
    }

    @Test
    void DSP10_onlyTheNextEventInSequenceIsAccepted() {
        String load = assignedLoad("SYN-ORDER");
        List<String> stops = dispatch(dispatcherA, orgA, load, UUID.randomUUID()).jsonPath().getList("stops.stopId", String.class);
        // Departing before arriving, or arriving at the delivery first, is refused and names the next event.
        for (String[] wrong : new String[][] {{stops.get(0), "departed"}, {stops.get(1), "arrived"}}) {
            Response refused = event(dispatcherA, orgA, load, wrong[0], wrong[1], hoursAgo(3), UUID.randomUUID());
            assertThat(refused.statusCode()).isEqualTo(409);
            assertThat(refused.jsonPath().getString("code")).isEqualTo("event-out-of-order");
            assertThat(refused.jsonPath().getString("detail")).isEqualTo("Next is: arrival at stop 1 (pickup).");
        }
        assertThat(event(dispatcherA, orgA, load, stops.get(0), "arrived", hoursAgo(3), UUID.randomUUID()).statusCode()).isEqualTo(201);
        // The same event again with a new key: refused, not recorded twice.
        assertThat(event(dispatcherA, orgA, load, stops.get(0), "arrived", hoursAgo(2), UUID.randomUUID()).jsonPath().getString("code"))
                .isEqualTo("event-out-of-order");
    }

    @Test
    void DSP10_eventTimesMustBeRealPastTimesInOrder() {
        String load = assignedLoad("SYN-TIMES");
        List<String> stops = dispatch(dispatcherA, orgA, load, UUID.randomUUID()).jsonPath().getList("stops.stopId", String.class);
        Map<String, String> wrong = Map.of(
                "tomorrow", "invalid-time",
                LocalDateTime.now(ZoneId.of("America/Edmonton")).plusHours(2).format(LOCAL), "time-in-future");
        for (Map.Entry<String, String> w : wrong.entrySet()) {
            Response refused = event(dispatcherA, orgA, load, stops.get(0), "arrived", w.getKey(), UUID.randomUUID());
            assertThat(refused.statusCode()).as(w.getKey()).isEqualTo(400);
            assertThat(refused.jsonPath().getString("code")).as(w.getKey()).isEqualTo(w.getValue());
        }
        assertThat(event(dispatcherA, orgA, load, stops.get(0), "arrived", hoursAgo(3), UUID.randomUUID()).statusCode()).isEqualTo(201);
        Response earlier = event(dispatcherA, orgA, load, stops.get(0), "departed", hoursAgo(4), UUID.randomUUID());
        assertThat(earlier.statusCode()).isEqualTo(400);
        assertThat(earlier.jsonPath().getString("code")).isEqualTo("time-before-previous");
    }

    @Test
    void SEC06_anotherCompanyCannotDispatchOrRecordEventsOnALoad() throws SQLException {
        String load = assignedLoad("SYN-PRIVATE");
        List<String> stops = dispatch(dispatcherA, orgA, load, UUID.randomUUID()).jsonPath().getList("stops.stopId", String.class);
        assertThat(dispatch(dispatcherB, orgB, load, UUID.randomUUID()).statusCode()).isEqualTo(404);
        assertThat(event(dispatcherB, orgB, load, stops.get(0), "arrived", hoursAgo(1), UUID.randomUUID()).statusCode()).isEqualTo(404);
        assertThat(texts("SELECT count(*)::text FROM fleetops.stop_event WHERE load_id = ?::uuid", load)).containsExactly("0");
    }

    @Test
    void DSP05_viewOnlyRolesCannotDispatchOrRecordEvents() throws SQLException {
        String support = "auth0|wf03-support-" + shortId();
        member(orgA, person(support), "support");
        String load = assignedLoad("SYN-VIEW");
        assertThat(dispatch(support, orgA, load, UUID.randomUUID()).statusCode()).isEqualTo(403);
        assertThat(texts("SELECT status FROM fleetops.freight_load WHERE id = ?::uuid", load)).containsExactly("planned");
    }

    // ---- helpers -----------------------------------------------------------------------------

    private static String hoursAgo(int hours) {
        return LocalDateTime.now(ZoneId.of("America/Edmonton")).minusHours(hours).format(LOCAL);
    }

    private Response dispatch(String subject, UUID organization, String loadId, UUID key) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, organization.toString())
                .header("Idempotency-Key", key.toString()).post("/api/v1/loads/" + loadId + "/dispatch");
    }

    private Response event(String subject, UUID organization, String loadId, String stopId, String type, String when, UUID key) {
        return given().auth().oauth2(ISSUER.accessToken(subject)).header(HEADER, organization.toString())
                .header("Idempotency-Key", key.toString()).contentType(ContentType.JSON)
                .body(Map.of("type", type, "occurredAt", when))
                .post("/api/v1/loads/" + loadId + "/stops/" + stopId + "/events");
    }

    /** A planned load in A with a driver and truck assigned through the WF-02 command (May 2027 window). */
    private String assignedLoad(String reference) {
        return assignedLoad(reference, "2027-05-04T10:00", "2027-05-04T14:00");
    }

    /** The same, with the window given as local times in the organization's zone. */
    private String assignedLoad(String reference, String start, String end) {
        String load = load(dispatcherA, orgA, reference);
        UUID driver = UUID.randomUUID();
        UUID truck = UUID.randomUUID();
        uncheckedAdmin("INSERT INTO fleetops.driver (id, organization_id, display_name) VALUES (?, ?, 'Synthetic Driver')", driver, orgA);
        uncheckedAdmin("INSERT INTO fleetops.truck (id, organization_id, unit_number) VALUES (?, ?, ?)", truck, orgA, "T-" + shortId());
        given().auth().oauth2(ISSUER.accessToken(dispatcherA)).header(HEADER, orgA.toString())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(ContentType.JSON)
                .body(Map.of("driverId", driver.toString(), "truckId", truck.toString(), "start", start, "end", end))
                .post("/api/v1/loads/" + load + "/assignment").then().statusCode(201);
        return load;
    }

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

    private static List<String> texts(String sql, String param) {
        List<String> found = new ArrayList<>();
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setString(1, param);
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    found.add(rs.getString(1));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return found;
    }

    private static UUID organization() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "dl-" + shortId());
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
