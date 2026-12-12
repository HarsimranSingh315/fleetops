package ca.fleetops.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import ca.fleetops.testsupport.PostgresIntegrationTest;

/**
 * WF-03 slice A (#91): the transition table, the status history and the stop-event rules hold in the database
 * itself, as the API's role (V202612101000). Synthetic data only.
 */
@SpringBootTest
class DeliveryDatabaseTest extends PostgresIntegrationTest {

    private UUID org;
    private UUID user;
    private UUID membership;

    @BeforeEach
    void syntheticCarrier() throws SQLException {
        org = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", org, "dd-" + shortId());
        user = UUID.randomUUID();
        admin("INSERT INTO fleetops.user_account (id, email, display_name) VALUES (?, ?, 'Synthetic Person')", user, user + "@example.test");
        membership = UUID.randomUUID();
        admin("INSERT INTO fleetops.membership (id, organization_id, user_id) VALUES (?, ?, ?)", membership, org, user);
    }

    @Test
    void DSP05_onlyTheTransitionsInTheTableAreAllowedAndEachIsRecorded() throws SQLException {
        UUID load = load();
        for (String jump : new String[] {"delivered", "in_transit"}) {
            assertThat(sqlState("UPDATE fleetops.freight_load SET status = '" + jump + "' WHERE id = '" + load + "'"))
                    .as("planned to %s", jump).isEqualTo("FO409");
        }
        for (String step : new String[] {"dispatched", "in_transit", "delivered"}) {
            assertThat(sqlState("UPDATE fleetops.freight_load SET status = '" + step + "' WHERE id = '" + load + "'"))
                    .as("to %s", step).isNull();
        }
        assertThat(sqlState("UPDATE fleetops.freight_load SET status = 'planned' WHERE id = '" + load + "'")).isEqualTo("FO409");
        assertThat(count("SELECT count(*) FROM fleetops.load_transition WHERE load_id = ? AND changed_by_user IS NOT NULL", load)).isEqualTo(3);
    }

    @Test
    void DSP05_theApiRoleCannotWriteStatusHistoryOrChangeEvents() throws SQLException {
        UUID load = load();
        assertThat(sqlState("INSERT INTO fleetops.load_transition (organization_id, load_id, from_status, to_status) "
                + "VALUES (fleetops.current_org_id(), '" + load + "', 'planned', 'delivered')")).isEqualTo("42501");
        assertThat(sqlState("UPDATE fleetops.stop_event SET occurred_at = now()")).isEqualTo("42501");
        assertThat(sqlState("DELETE FROM fleetops.stop_event")).isEqualTo("42501");
    }

    @Test
    void DSP10_oneArrivalPerStopNotInTheFutureAndOnlyForThatLoadsStops() throws SQLException {
        UUID load = load();
        UUID otherLoad = load();
        UUID stop = firstStop(load);
        String insert = "INSERT INTO fleetops.stop_event (organization_id, load_id, stop_id, event_type, occurred_at, recorded_by_membership) "
                + "VALUES (fleetops.current_org_id(), '%s', '%s', 'arrived', %s, '" + membership + "')";
        assertThat(sqlState(insert.formatted(load, stop, "now() - interval '1 hour'"))).isNull();
        assertThat(sqlState(insert.formatted(load, stop, "now() - interval '30 minutes'"))).isEqualTo("23505");
        assertThat(sqlState(insert.formatted(otherLoad, firstStop(otherLoad), "now() + interval '1 day'"))).isEqualTo("23514");
        // A stop of another load can't be recorded under this load.
        assertThat(sqlState(insert.formatted(load, firstStop(otherLoad), "now() - interval '1 hour'"))).isEqualTo("23503");
    }

    // ---- helpers ---------------------------------------------------------------------------------

    @Test
    void DSP05_deliveryCompletesTheAssignmentReleasesItsBookingsAndNeitherGoesBack() throws SQLException {
        UUID load = load();
        UUID driver = UUID.randomUUID();
        UUID truck = UUID.randomUUID();
        admin("INSERT INTO fleetops.driver (id, organization_id, display_name) VALUES (?, ?, 'Synthetic Driver')", driver, org);
        admin("INSERT INTO fleetops.truck (id, organization_id, unit_number) VALUES (?, ?, ?)", truck, org, "DD-" + shortId());
        admin("""
                WITH a AS (
                    INSERT INTO fleetops.load_assignment (organization_id, load_id, driver_id, truck_id, window_range, created_by_membership)
                    VALUES (?, ?, ?, ?, tstzrange('2027-05-04 10:00+00', '2027-05-04 14:00+00', '[)'), ?)
                    RETURNING id, organization_id, driver_id, truck_id, window_range)
                INSERT INTO fleetops.resource_booking (organization_id, booking_type, driver_id, truck_id, assignment_id, window_range)
                SELECT organization_id, 'assignment', driver_id, NULL, id, window_range FROM a
                UNION ALL
                SELECT organization_id, 'assignment', NULL, truck_id, id, window_range FROM a""", org, load, driver, truck, membership);
        String forLoad = " WHERE load_id = '" + load + "'";
        String bookings = " WHERE assignment_id = (SELECT id FROM fleetops.load_assignment" + forLoad + ")";
        // Only active -> completed, and only through delivery.
        assertThat(sqlState("UPDATE fleetops.load_assignment SET status = 'completed', completed_at = now()" + forLoad)).isEqualTo("FO409");
        assertThat(sqlState("UPDATE fleetops.load_assignment SET status = 'active'" + forLoad)).isNull();
        for (String step : new String[] {"dispatched", "in_transit", "delivered"}) {
            assertThat(sqlState("UPDATE fleetops.freight_load SET status = '" + step + "' WHERE id = '" + load + "'")).as(step).isNull();
        }
        assertThat(count("SELECT count(*) FROM fleetops.load_assignment WHERE load_id = ? AND status = 'completed' AND completed_at IS NOT NULL",
                load)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM fleetops.resource_booking WHERE status = 'released' AND assignment_id = "
                + "(SELECT id FROM fleetops.load_assignment WHERE load_id = ?)", load)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM fleetops.audit_event WHERE action = 'assignment.completed' AND target_id = "
                + "(SELECT id FROM fleetops.load_assignment WHERE load_id = ?)", load)).isEqualTo(1);
        // Nothing goes back, and the completion time is set once.
        assertThat(sqlState("UPDATE fleetops.load_assignment SET status = 'active', completed_at = NULL" + forLoad)).isEqualTo("FO409");
        assertThat(sqlState("UPDATE fleetops.load_assignment SET completed_at = now()" + forLoad)).isEqualTo("FO409");
        assertThat(sqlState("UPDATE fleetops.resource_booking SET status = 'active'" + bookings)).isEqualTo("FO409");
        // The truck is free in that window again.
        assertThat(sqlState("INSERT INTO fleetops.resource_booking (organization_id, booking_type, truck_id, window_range) VALUES "
                + "(fleetops.current_org_id(), 'out_of_service', '" + truck + "', tstzrange('2027-05-04 11:00+00', '2027-05-04 12:00+00', '[)'))"))
                .isNull();
    }

    /** Runs one statement as the API role in its own transaction; returns its SQLSTATE, or null when it committed. */
    private String sqlState(String sql) throws SQLException {
        try (Connection c = connectAs(APP, APP_PASSWORD)) {
            c.setAutoCommit(false);
            try (PreparedStatement s = c.prepareStatement("SELECT set_config('app.org_id', ?, true), set_config('app.user_id', ?, true)")) {
                s.setString(1, org.toString());
                s.setString(2, user.toString());
                s.executeQuery().close();
            }
            try (Statement st = c.createStatement()) {
                st.execute(sql);
                c.commit();
                return null;
            } catch (SQLException e) {
                return e.getSQLState();
            }
        }
    }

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
            s.setObject(1, org);
            s.setString(2, "DD-" + shortId());
            s.setObject(3, membership);
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private static UUID firstStop(UUID load) throws SQLException {
        try (Connection c = connectAsAdministrator(); PreparedStatement s = c.prepareStatement(
                "SELECT id FROM fleetops.load_stop WHERE load_id = ? AND sequence = 1")) {
            s.setObject(1, load);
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
