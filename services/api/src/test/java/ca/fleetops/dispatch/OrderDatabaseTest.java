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
 * WF-01 (#81): the order, load and stop rules hold in the database itself, as the API's own role
 * (fleetops_app), even if application code were wrong (V202612061400). Synthetic data only.
 */
@SpringBootTest
class OrderDatabaseTest extends PostgresIntegrationTest {

    private UUID org;
    private UUID otherOrg;
    private UUID dispatcher;
    private UUID membership;
    private UUID otherDispatcher;

    @BeforeEach
    void syntheticCarriers() throws SQLException {
        org = organization();
        otherOrg = organization();
        dispatcher = person();
        membership = member(org, dispatcher, "dispatcher");
        otherDispatcher = person();
        member(otherOrg, otherDispatcher, "dispatcher");
    }

    @Test
    void DSP02_aLoadMustHaveAPickupFirstAndADeliveryLastWhenTheTransactionCommits() throws SQLException {
        String[][] routes = {
            {},
            {"pickup"},
            {"delivery", "pickup"},
            {"pickup", "pickup"},
        };
        for (String[] route : routes) {
            try (Connection c = connectAs(APP, APP_PASSWORD)) {
                begin(c, org, dispatcher);
                UUID load = orderWithLoad(c, "DB-" + shortId());
                for (int i = 0; i < route.length; i++) {
                    stop(c, load, i + 1, route[i]);
                }
                assertThatThrownBy(c::commit).as("route %s", String.join(",", route)).isInstanceOf(SQLException.class)
                        .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("FO422"));
            }
        }
        // Gaps in the sequence are refused too.
        try (Connection c = connectAs(APP, APP_PASSWORD)) {
            begin(c, org, dispatcher);
            UUID load = orderWithLoad(c, "DB-GAP-" + shortId());
            stop(c, load, 1, "pickup");
            stop(c, load, 3, "delivery");
            assertThatThrownBy(c::commit).isInstanceOf(SQLException.class);
        }
        assertThat(count("SELECT count(*) FROM fleetops.freight_order WHERE organization_id = ?", org)).isZero();
    }

    @Test
    void DSP02_aValidRouteCommitsAndAnOrderHasOnlyOneLoad() throws SQLException {
        UUID order;
        try (Connection c = connectAs(APP, APP_PASSWORD)) {
            begin(c, org, dispatcher);
            UUID load = orderWithLoad(c, "DB-OK-" + shortId());
            stop(c, load, 1, "pickup");
            stop(c, load, 2, "pickup");
            stop(c, load, 3, "delivery");
            // Read before commit: the tenant setting lasts only for this transaction.
            order = uuid(c, "SELECT order_id FROM fleetops.freight_load WHERE id = '" + load + "'");
            c.commit();
        }
        try (Connection c = connectAs(APP, APP_PASSWORD)) {
            begin(c, org, dispatcher);
            try (Statement s = c.createStatement()) {
                assertThatThrownBy(() -> s.execute("INSERT INTO fleetops.freight_load (organization_id, order_id) VALUES ('"
                        + org + "', '" + order + "')")).isInstanceOf(SQLException.class)
                        .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("23505"));
            }
            c.rollback();
        }
    }

    @Test
    void SEC03_aStopCannotBeAddedToAnotherOrganizationsLoad() throws SQLException {
        UUID load;
        try (Connection c = connectAs(APP, APP_PASSWORD)) {
            begin(c, org, dispatcher);
            load = orderWithLoad(c, "DB-A-" + shortId());
            stop(c, load, 1, "pickup");
            stop(c, load, 2, "delivery");
            c.commit();
        }
        try (Connection c = connectAs(APP, APP_PASSWORD)) {
            begin(c, otherOrg, otherDispatcher);
            assertThat(count(c, "SELECT count(*) FROM fleetops.freight_load")).isZero();
            UUID foreignLoad = load;
            assertThatThrownBy(() -> stop(c, foreignLoad, 3, "delivery")).isInstanceOf(SQLException.class)
                    .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("23503"));
            c.rollback();
        }
        assertThat(count("SELECT count(*) FROM fleetops.load_stop WHERE load_id = ?", load)).isEqualTo(2);
    }

    @Test
    void DSP02_theApiRoleCannotDeleteOrdersLoadsOrStops() throws SQLException {
        for (String table : new String[] {"freight_order", "freight_load", "load_stop"}) {
            try (Connection c = connectAs(APP, APP_PASSWORD)) {
                begin(c, org, dispatcher);
                try (Statement s = c.createStatement()) {
                    assertThatThrownBy(() -> s.execute("DELETE FROM fleetops." + table)).as(table)
                            .isInstanceOf(SQLException.class)
                            .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("42501"));
                }
                c.rollback();
            }
        }
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private UUID orderWithLoad(Connection c, String reference) throws SQLException {
        UUID order = uuid(c, "INSERT INTO fleetops.freight_order (organization_id, reference, created_by_membership) VALUES ('"
                + org + "', '" + reference + "', '" + membership + "') RETURNING id");
        return uuid(c, "INSERT INTO fleetops.freight_load (organization_id, order_id) VALUES ('" + org + "', '" + order
                + "') RETURNING id");
    }

    private static void stop(Connection c, UUID load, int sequence, String type) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("""
                INSERT INTO fleetops.load_stop (organization_id, load_id, sequence, stop_type, location_label)
                VALUES (fleetops.current_org_id(), ?, ?, ?, 'Synthetic place')""")) {
            s.setObject(1, load);
            s.setInt(2, sequence);
            s.setString(3, type);
            s.executeUpdate();
        }
    }

    private static UUID uuid(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getObject(1, UUID.class);
        }
    }

    private static long count(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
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

    private static void begin(Connection c, UUID organization, UUID user) throws SQLException {
        c.setAutoCommit(false);
        try (PreparedStatement s = c.prepareStatement("SELECT set_config('app.org_id', ?, true), set_config('app.user_id', ?, true)")) {
            s.setString(1, organization.toString());
            s.setString(2, user.toString());
            s.executeQuery().close();
        }
    }

    private static UUID organization() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')", id, "od-" + shortId());
        return id;
    }

    private static UUID person() throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.user_account (id, email, display_name) VALUES (?, ?, 'Synthetic Person')", id, id + "@example.test");
        return id;
    }

    private static UUID member(UUID organization, UUID user, String role) throws SQLException {
        UUID id = UUID.randomUUID();
        admin("INSERT INTO fleetops.membership (id, organization_id, user_id) VALUES (?, ?, ?)", id, organization, user);
        admin("INSERT INTO fleetops.membership_role (organization_id, membership_id, role) VALUES (?, ?, ?)", organization, id, role);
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
