package ca.fleetops.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import ca.fleetops.testsupport.PostgresIntegrationTest;

/**
 * WF-02 (#87; DSP-04, K-08): the booking rules hold in the database itself, as the API's role, including
 * when two transactions race. Synthetic data only.
 */
@SpringBootTest
class AssignmentDatabaseTest extends PostgresIntegrationTest {

    private UUID org;
    private UUID user;
    private UUID truck;

    @BeforeEach
    void syntheticCarrier() throws SQLException {
        org = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", org, "ad-" + shortId());
        user = UUID.randomUUID();
        admin("INSERT INTO fleetops.user_account (id, email, display_name) VALUES (?, ?, 'Synthetic Person')", user, user + "@example.test");
        truck = UUID.randomUUID();
        admin("INSERT INTO fleetops.truck (id, organization_id, unit_number) VALUES (?, ?, ?)", truck, org, "T-" + shortId());
    }

    @Test
    void DSP04_touchingWindowsAreAllowedAndOverlappingOnesRefused() throws SQLException {
        outOfService("2027-05-04 10:00+00", "2027-05-04 12:00+00");
        outOfService("2027-05-04 12:00+00", "2027-05-04 14:00+00");
        assertThatThrownBy(() -> outOfService("2027-05-04 13:59+00", "2027-05-04 15:00+00")).isInstanceOf(SQLException.class)
                .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("23P01"));
        // A released booking no longer blocks the window.
        admin("UPDATE fleetops.resource_booking SET status = 'released' WHERE truck_id = ? AND lower(window_range) = '2027-05-04 12:00+00'", truck);
        outOfService("2027-05-04 13:00+00", "2027-05-04 15:00+00");
    }

    @Test
    void DSP04_twoOverlappingBookingsRacingForOneTruckExactlyOneWins() throws Exception {
        try (Connection first = connectAs(APP, APP_PASSWORD); Connection second = connectAs(APP, APP_PASSWORD)) {
            begin(first);
            begin(second);
            insertOutOfService(first, "2027-06-01 10:00+00", "2027-06-01 14:00+00");
            // The second transaction waits for the first (same truck, overlapping window)...
            CompletableFuture<SQLException> waiting = CompletableFuture.supplyAsync(() -> {
                try {
                    insertOutOfService(second, "2027-06-01 13:00+00", "2027-06-01 15:00+00");
                    second.commit();
                    return null;
                } catch (SQLException e) {
                    return e;
                }
            });
            Thread.sleep(300);
            assertThat(waiting.isDone()).as("the second transaction waits").isFalse();
            // ...and is refused once the first commits.
            first.commit();
            SQLException refused = waiting.get(10, TimeUnit.SECONDS);
            assertThat(refused != null).as("the second transaction is refused").isTrue();
            assertThat(refused.getSQLState()).isEqualTo("23P01");
        }
        assertThat(count("SELECT count(*) FROM fleetops.resource_booking WHERE truck_id = ?", truck)).isEqualTo(1);
    }

    /**
     * #89: a reserved assignment has exactly one active driver booking and one active truck booking, with its
     * own driver, truck and window. Each case runs as the API role in one transaction.
     */
    @Test
    void DSP04_aReservationMustHaveExactlyItsOwnDriverAndTruckBookings() throws SQLException {
        UUID membership = UUID.randomUUID();
        admin("INSERT INTO fleetops.membership (id, organization_id, user_id) VALUES (?, ?, ?)", membership, org, user);
        UUID driver = UUID.randomUUID();
        admin("INSERT INTO fleetops.driver (id, organization_id, display_name) VALUES (?, ?, 'Synthetic Driver')", driver, org);
        UUID otherTruck = UUID.randomUUID();
        admin("INSERT INTO fleetops.truck (id, organization_id, unit_number) VALUES (?, ?, ?)", otherTruck, org, "T-" + shortId());
        String driverRow = "INSERT INTO fleetops.resource_booking (organization_id, booking_type, driver_id, assignment_id, window_range) "
                + "SELECT organization_id, 'assignment', driver_id, id, window_range FROM fleetops.load_assignment WHERE id = '%1$s'";
        String truckRow = "INSERT INTO fleetops.resource_booking (organization_id, booking_type, truck_id, assignment_id, window_range) "
                + "SELECT organization_id, 'assignment', truck_id, id, window_range FROM fleetops.load_assignment WHERE id = '%1$s'";
        String[][] cases = {
            // what is written after the assignment, the expected SQLSTATE (null: commits)
            {driverRow + "; " + truckRow, null},
            {"SELECT 1", "FO422"},
            {driverRow, "FO422"},
            {driverRow + "; INSERT INTO fleetops.resource_booking (organization_id, booking_type, truck_id, assignment_id, window_range) "
                    + "SELECT organization_id, 'assignment', '" + otherTruck + "', id, window_range FROM fleetops.load_assignment WHERE id = '%1$s'",
                "23503"},
            {driverRow + "; INSERT INTO fleetops.resource_booking (organization_id, booking_type, truck_id, assignment_id, window_range) "
                    + "SELECT organization_id, 'assignment', truck_id, id, tstzrange(lower(window_range), upper(window_range) + interval '1 hour', '[)') "
                    + "FROM fleetops.load_assignment WHERE id = '%1$s'", "23503"},
            {driverRow + "; " + truckRow + "; INSERT INTO fleetops.resource_booking (organization_id, booking_type, driver_id, assignment_id, window_range) "
                    + "SELECT organization_id, 'assignment', driver_id, id, tstzrange(upper(window_range), upper(window_range) + interval '1 hour', '[)') "
                    + "FROM fleetops.load_assignment WHERE id = '%1$s'", "23505"},
            {driverRow + "; " + truckRow + "; UPDATE fleetops.resource_booking SET status = 'released' WHERE assignment_id = '%1$s' AND truck_id IS NOT NULL",
                "FO422"},
        };
        int month = 1;
        for (String[] c : cases) {
            UUID load = syntheticLoad(membership);
            UUID assignment = UUID.randomUUID();
            String day = "2028-%02d-10".formatted(month++);
            SQLException failure = null;
            try (Connection conn = connectAs(APP, APP_PASSWORD)) {
                begin(conn);
                try (Statement st = conn.createStatement()) {
                    st.execute("INSERT INTO fleetops.load_assignment (id, organization_id, load_id, driver_id, truck_id, window_range, "
                            + "created_by_membership) VALUES ('" + assignment + "', fleetops.current_org_id(), '" + load + "', '" + driver
                            + "', '" + truck + "', tstzrange('" + day + " 10:00+00', '" + day + " 14:00+00', '[)'), '" + membership + "')");
                    for (String statement : c[0].formatted(assignment).split("; ")) {
                        st.execute(statement);
                    }
                    conn.commit();
                } catch (SQLException e) {
                    failure = e;
                }
            }
            if (c[1] == null) {
                assertThat(failure == null).as("complete reservation commits: %s", failure == null ? "" : failure.getMessage()).isTrue();
            } else {
                assertThat(failure != null).as("expected %s for: %s", c[1], c[0]).isTrue();
                assertThat(failure.getSQLState()).as("%s", c[0]).isEqualTo(c[1]);
            }
        }
        assertThat(count("SELECT count(*) FROM fleetops.load_assignment WHERE organization_id = ?", org)).isEqualTo(1);
    }

    @Test
    void DSP04_onlyHalfOpenBoundedWindowsOfAtMostFourteenDaysAreStored() {
        for (String range : new String[] {
                "tstzrange('2027-05-04 10:00+00', '2027-05-04 12:00+00', '[]')",
                "tstzrange('2027-05-04 10:00+00', NULL, '[)')",
                "tstzrange('2027-05-04 10:00+00', '2027-05-04 10:00+00', '[)')",
                "tstzrange('2027-05-04 10:00+00', '2027-05-19 10:00+00', '[)')"}) {
            assertThatThrownBy(() -> admin("INSERT INTO fleetops.resource_booking (organization_id, booking_type, truck_id, window_range) "
                    + "VALUES (?, 'out_of_service', ?, " + range + ")", org, truck)).as(range).isInstanceOf(SQLException.class)
                    .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("23514"));
        }
    }

    @Test
    void DSP03_theApiRoleCannotAddOrDeleteDriversAndTrucks() throws SQLException {
        for (String write : new String[] {
                "INSERT INTO fleetops.driver (organization_id, display_name) VALUES (fleetops.current_org_id(), 'X')",
                "INSERT INTO fleetops.truck (organization_id, unit_number) VALUES (fleetops.current_org_id(), 'X')",
                "DELETE FROM fleetops.truck",
                "DELETE FROM fleetops.resource_booking",
                "DELETE FROM fleetops.load_assignment"}) {
            try (Connection c = connectAs(APP, APP_PASSWORD)) {
                begin(c);
                try (Statement s = c.createStatement()) {
                    assertThatThrownBy(() -> s.execute(write)).as(write).isInstanceOf(SQLException.class)
                            .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("42501"));
                }
                c.rollback();
            }
        }
    }

    /**
     * UX-06: the API turns local times into instants with Java's time-zone data, and the database and the
     * website read them with their own copies. If those copies disagree (for example an old JDK after a
     * province changes its clock rules), a window entered as 10:00 would show as 11:00. Fails loudly instead.
     */
    @Test
    void UX06_javaAndPostgresqlAgreeOnTheOrganizationTimeZones() throws SQLException {
        for (String zone : new String[] {"America/Edmonton", "America/Vancouver", "America/Regina", "America/Winnipeg",
                "America/Toronto", "America/Halifax", "America/Chicago", "America/Denver", "America/Los_Angeles"}) {
            for (String instant : new String[] {"2026-01-15T12:00:00Z", "2026-07-15T12:00:00Z", "2027-01-15T12:00:00Z",
                    "2027-07-15T12:00:00Z"}) {
                ZoneOffset javaOffset = Instant.parse(instant).atZone(ZoneId.of(zone)).getOffset();
                try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(
                        "SELECT extract(epoch FROM (?::timestamptz AT TIME ZONE ?) - (?::timestamptz AT TIME ZONE 'UTC'))::int")) {
                    s.setString(1, instant);
                    s.setString(2, zone);
                    s.setString(3, instant);
                    try (ResultSet rs = s.executeQuery()) {
                        rs.next();
                        assertThat(rs.getInt(1)).as("%s at %s: PostgreSQL vs Java (%s)", zone, instant, javaOffset)
                                .isEqualTo(javaOffset.getTotalSeconds());
                    }
                }
            }
        }
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private void outOfService(String from, String to) throws SQLException {
        try (Connection c = connectAs(APP, APP_PASSWORD)) {
            begin(c);
            insertOutOfService(c, from, to);
            c.commit();
        }
    }

    private void insertOutOfService(Connection c, String from, String to) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("""
                INSERT INTO fleetops.resource_booking (organization_id, booking_type, truck_id, window_range)
                VALUES (fleetops.current_org_id(), 'out_of_service', ?, tstzrange(?::timestamptz, ?::timestamptz, '[)'))""")) {
            s.setObject(1, truck);
            s.setString(2, from);
            s.setString(3, to);
            s.executeUpdate();
        }
    }

    /** A planned synthetic load with two stops, made by the administrator in one statement. */
    private UUID syntheticLoad(UUID membership) throws SQLException {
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
            s.setString(2, "AD-" + shortId());
            s.setObject(3, membership);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private void begin(Connection c) throws SQLException {
        c.setAutoCommit(false);
        try (PreparedStatement s = c.prepareStatement("SELECT set_config('app.org_id', ?, true), set_config('app.user_id', ?, true)")) {
            s.setString(1, org.toString());
            s.setString(2, user.toString());
            s.executeQuery().close();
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
