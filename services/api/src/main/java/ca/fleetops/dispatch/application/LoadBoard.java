package ca.fleetops.dispatch.application;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.dispatch.domain.ShownTime;
import ca.fleetops.dispatch.domain.StopProgress;
import ca.fleetops.platform.authorization.CurrentPermissions;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.platform.tenancy.application.TenantContext;

/**
 * The dispatch board for WF-01 (DSP-07, first slice): the selected organization's loads, newest first, with
 * their order's reference, their stops and (WF-02) their current assignment. Row-level security limits every query to the selected
 * organization, so another organization's load is simply not found (404). No filters, search or paging yet.
 */
@Service
public class LoadBoard {

    /** The board shows at most this many loads, newest first (enough for the local demo; paging later). */
    public static final int LIMIT = 200;

    private static final String LOADS = """
            SELECT l.id, l.status, o.id, o.reference, o.status, l.created_at,
                   a.id, a.status, d.id, d.display_name, t.id, t.unit_number, lower(a.window_range), upper(a.window_range),
                   org.time_zone
            FROM fleetops.freight_load l
            JOIN fleetops.freight_order o ON o.organization_id = l.organization_id AND o.id = l.order_id
            JOIN fleetops.organization org ON org.id = l.organization_id
            LEFT JOIN fleetops.load_assignment a
                   ON a.organization_id = l.organization_id AND a.load_id = l.id AND a.status IN ('reserved', 'active')
            LEFT JOIN fleetops.driver d ON d.organization_id = a.organization_id AND d.id = a.driver_id
            LEFT JOIN fleetops.truck t ON t.organization_id = a.organization_id AND t.id = a.truck_id
            """;

    private static final RowMapper<LoadView> ROW = (rs, n) -> new LoadView(rs.getObject(1, UUID.class), rs.getString(2),
            rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant(), List.of(),
            rs.getObject(7) == null ? null : LoadView.AssignmentView.of(rs.getObject(7, UUID.class), rs.getString(8),
                    rs.getObject(9, UUID.class), rs.getString(10), rs.getObject(11, UUID.class), rs.getString(12),
                    rs.getTimestamp(13).toInstant(), rs.getTimestamp(14).toInstant(), rs.getString(15)), null);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final CurrentPermissions permissions;

    public LoadBoard(JdbcTemplate jdbc, TransactionTemplate transactions, CurrentPermissions permissions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.permissions = permissions;
    }

    /** The newest loads of the selected organization. */
    public List<LoadView> list() {
        return transactions.execute(status -> {
            requireMayView();
            return withStops(jdbc.query(LOADS + " ORDER BY l.created_at DESC, l.id LIMIT " + LIMIT, ROW));
        });
    }

    /** One load of the selected organization, or {@code NOT_FOUND} (also for another organization's load). */
    public LoadView get(UUID loadId) {
        return transactions.execute(status -> {
            requireMayView();
            return find(loadId).orElseThrow(() -> new DispatchProblem(DispatchProblem.Kind.NOT_FOUND));
        });
    }

    /** For the services of this module, inside their own transaction (no permission check here). */
    Optional<LoadView> find(UUID loadId) {
        List<LoadView> found = withStops(jdbc.query(LOADS + " WHERE l.id = ?", ROW, loadId));
        return found.stream().findFirst();
    }

    /**
     * For other modules (WF-03 documents), inside their own transaction: the status of one of the selected
     * organization's loads, or empty when there is no such load here (another organization's load included).
     * No permission check: the caller checks its own.
     */
    public Optional<String> currentStatus(UUID loadId) {
        return jdbc.queryForList("SELECT status FROM fleetops.freight_load WHERE id = ?", String.class, loadId).stream().findFirst();
    }

    /**
     * Like {@link #currentStatus}, and locks the load until the caller's transaction ends, so two commands on
     * the same load (for example two POD uploads numbering their versions) run one after the other.
     */
    public Optional<String> lockedStatus(UUID loadId) {
        return jdbc.queryForList("SELECT status FROM fleetops.freight_load WHERE id = ? FOR UPDATE", String.class, loadId).stream()
                .findFirst();
    }

    /** For other modules (WF-04 billing): a delivered load and when it was delivered. */
    public record DeliveredLoad(UUID loadId, UUID orderId, String orderReference, Instant deliveredAt) {
    }

    private static final String DELIVERED_AT = """
            coalesce((SELECT max(e.occurred_at) FROM fleetops.stop_event e WHERE e.organization_id = l.organization_id AND e.load_id = l.id),
                     (SELECT max(t.changed_at) FROM fleetops.load_transition t
                       WHERE t.organization_id = l.organization_id AND t.load_id = l.id AND t.to_status = 'delivered'),
                     l.updated_at)""";

    /**
     * For other modules, inside their own transaction (they check their own permission): the selected
     * organization's delivered loads, oldest delivery first, then by load ID (a stable order for paging).
     * "Delivered at" is the last stop event (the delivery departure), else when the status changed.
     */
    public List<DeliveredLoad> delivered(int offset, int limit) {
        return jdbc.query("SELECT l.id, o.id, o.reference, " + DELIVERED_AT + """
                 AS delivered_at
                FROM fleetops.freight_load l
                JOIN fleetops.freight_order o ON o.organization_id = l.organization_id AND o.id = l.order_id
                WHERE l.status = 'delivered'
                ORDER BY delivered_at, l.id
                OFFSET ? LIMIT ?""",
                (rs, n) -> new DeliveredLoad(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getTimestamp(4).toInstant()), offset, limit);
    }

    /** For other modules (WF-04 customers), inside their transaction: whether this organization has the order. */
    public boolean orderExists(UUID orderId) {
        return !jdbc.queryForList("SELECT 1 FROM fleetops.freight_order WHERE id = ?", Integer.class, orderId).isEmpty();
    }

    /** For other modules (WF-04 billing): the order of one of this organization's loads, if any. */
    public java.util.Optional<UUID> orderOf(UUID loadId) {
        return jdbc.queryForList("SELECT order_id FROM fleetops.freight_load WHERE id = ?", UUID.class, loadId).stream().findFirst();
    }

    /** How many delivered loads the selected organization has. */
    /** For read models (G-1, #155), inside the caller's transaction: each load's order reference, in one query. */
    public java.util.Map<UUID, String> orderReferences(java.util.Collection<UUID> loadIds) {
        java.util.Map<UUID, String> found = new java.util.HashMap<>();
        if (loadIds.isEmpty()) {
            return found;
        }
        String ids = "{" + String.join(",", loadIds.stream().map(UUID::toString).toList()) + "}";
        jdbc.query("""
                SELECT l.id, o.reference FROM fleetops.freight_load l
                JOIN fleetops.freight_order o ON o.organization_id = l.organization_id AND o.id = l.order_id
                WHERE l.id = ANY (?::uuid[])
                """, (org.springframework.jdbc.core.RowCallbackHandler) rs -> found.put(rs.getObject(1, UUID.class), rs.getString(2)), ids);
        return found;
    }

    /** The order of each load (inside the caller's transaction; G-6). Unknown loads are left out. */
    public java.util.Map<UUID, UUID> ordersOfLoads(java.util.Collection<UUID> loadIds) {
        java.util.Map<UUID, UUID> found = new java.util.HashMap<>();
        if (loadIds.isEmpty()) {
            return found;
        }
        String ids = "{" + String.join(",", loadIds.stream().map(UUID::toString).toList()) + "}";
        jdbc.query("SELECT id, order_id FROM fleetops.freight_load WHERE id = ANY (?::uuid[])",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> found.put(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)),
                ids);
        return found;
    }

    /** One load, if it is delivered (inside the caller's transaction; #153). */
    public Optional<DeliveredLoad> deliveredLoad(UUID loadId) {
        return jdbc.query("SELECT l.id, o.id, o.reference, " + DELIVERED_AT + """
                 AS delivered_at
                FROM fleetops.freight_load l
                JOIN fleetops.freight_order o ON o.organization_id = l.organization_id AND o.id = l.order_id
                WHERE l.status = 'delivered' AND l.id = ?""",
                (rs, n) -> new DeliveredLoad(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getTimestamp(4).toInstant()), loadId).stream().findFirst();
    }

    public int deliveredCount() {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM fleetops.freight_load WHERE status = 'delivered'", Integer.class);
        return count == null ? 0 : count;
    }

    void requireMayView() {
        if (TenantContext.current().organization().isEmpty()) {
            throw new DispatchProblem(DispatchProblem.Kind.ORGANIZATION_REQUIRED);
        }
        if (!permissions.allow(Permission.LOADS_VIEW)) {
            throw new DispatchProblem(DispatchProblem.Kind.NOT_ALLOWED);
        }
    }

    /**
     * Adds each load's stops in sequence, with their arrival and departure (WF-03), and the next event the
     * office can record on a dispatched or in-transit load. One query for all the loads.
     */
    private List<LoadView> withStops(List<LoadView> loads) {
        if (loads.isEmpty()) {
            return loads;
        }
        ZoneId zone = ZoneId.of(jdbc.queryForObject(
                "SELECT time_zone FROM fleetops.organization WHERE id = fleetops.current_org_id()", String.class));
        Map<UUID, List<LoadView.StopView>> stops = new LinkedHashMap<>();
        loads.forEach(l -> stops.put(l.loadId(), new ArrayList<>()));
        // UUIDs only (from the query above), as a PostgreSQL array literal.
        String ids = "{" + String.join(",", stops.keySet().stream().map(UUID::toString).toList()) + "}";
        jdbc.query("""
                SELECT s.load_id, s.id, s.sequence, s.stop_type, s.location_label, arr.occurred_at, dep.occurred_at
                FROM fleetops.load_stop s
                LEFT JOIN fleetops.stop_event arr
                       ON arr.organization_id = s.organization_id AND arr.stop_id = s.id AND arr.event_type = 'arrived'
                LEFT JOIN fleetops.stop_event dep
                       ON dep.organization_id = s.organization_id AND dep.stop_id = s.id AND dep.event_type = 'departed'
                WHERE s.load_id = ANY (?::uuid[]) ORDER BY s.load_id, s.sequence""",
                (RowCallbackHandler) rs -> {
                    Instant arrived = rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toInstant();
                    Instant departed = rs.getTimestamp(7) == null ? null : rs.getTimestamp(7).toInstant();
                    stops.get(rs.getObject(1, UUID.class)).add(new LoadView.StopView(rs.getObject(2, UUID.class), rs.getInt(3),
                            rs.getString(4), rs.getString(5), arrived, arrived == null ? null : ShownTime.at(arrived, zone),
                            departed, departed == null ? null : ShownTime.at(departed, zone), false, false));
                },
                ids);
        List<LoadView> result = new ArrayList<>();
        Instant now = Instant.now();
        for (LoadView l : loads) {
            List<LoadView.StopView> loadStops = stops.get(l.loadId()).stream().map(s -> s.withWindow(l.assignment())).toList();
            result.add(l.withStops(loadStops, nextEvent(l.status(), loadStops, zone, now)));
        }
        return result;
    }

    /**
     * The next event on a dispatched or in-transit load (StopProgress), or null; with the time to fill in: now,
     * or the latest recorded event if that is later (events may be up to 10 minutes ahead), to the minute.
     */
    static LoadView.NextEventView nextEvent(String loadStatus, List<LoadView.StopView> stops, ZoneId zone, Instant now) {
        if (!"dispatched".equals(loadStatus) && !"in_transit".equals(loadStatus)) {
            return null;
        }
        StopProgress.Next next = StopProgress.next(stops.stream()
                .map(s -> new StopProgress.Stop(s.sequence(), s.arrivedAt() != null, s.departedAt() != null)).toList());
        if (next == null) {
            return null;
        }
        LoadView.StopView stop = stops.stream().filter(s -> s.sequence() == next.sequence()).findFirst().orElseThrow();
        Instant suggested = now;
        for (LoadView.StopView s : stops) {
            for (Instant recorded : new Instant[] {s.arrivedAt(), s.departedAt()}) {
                if (recorded != null && recorded.isAfter(suggested)) {
                    suggested = recorded;
                }
            }
        }
        return new LoadView.NextEventView(stop.stopId(), stop.sequence(), stop.type(), next.eventType(), ShownTime.local(suggested, zone));
    }
}
