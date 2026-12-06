package ca.fleetops.dispatch.application;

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
                   ON a.organization_id = l.organization_id AND a.load_id = l.id AND a.status = 'reserved'
            LEFT JOIN fleetops.driver d ON d.organization_id = a.organization_id AND d.id = a.driver_id
            LEFT JOIN fleetops.truck t ON t.organization_id = a.organization_id AND t.id = a.truck_id
            """;

    private static final RowMapper<LoadView> ROW = (rs, n) -> new LoadView(rs.getObject(1, UUID.class), rs.getString(2),
            rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant(), List.of(),
            rs.getObject(7) == null ? null : new LoadView.AssignmentView(rs.getObject(7, UUID.class), rs.getString(8),
                    rs.getObject(9, UUID.class), rs.getString(10), rs.getObject(11, UUID.class), rs.getString(12),
                    rs.getTimestamp(13).toInstant(), rs.getTimestamp(14).toInstant(), rs.getString(15)));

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

    void requireMayView() {
        if (TenantContext.current().organization().isEmpty()) {
            throw new DispatchProblem(DispatchProblem.Kind.ORGANIZATION_REQUIRED);
        }
        if (!permissions.allow(Permission.LOADS_VIEW)) {
            throw new DispatchProblem(DispatchProblem.Kind.NOT_ALLOWED);
        }
    }

    /** Adds each load's stops, in sequence, with one query. */
    private List<LoadView> withStops(List<LoadView> loads) {
        if (loads.isEmpty()) {
            return loads;
        }
        Map<UUID, List<LoadView.StopView>> stops = new LinkedHashMap<>();
        loads.forEach(l -> stops.put(l.loadId(), new ArrayList<>()));
        // UUIDs only (from the query above), as a PostgreSQL array literal.
        String ids = "{" + String.join(",", stops.keySet().stream().map(UUID::toString).toList()) + "}";
        jdbc.query("""
                SELECT load_id, sequence, stop_type, location_label FROM fleetops.load_stop
                WHERE load_id = ANY (?::uuid[]) ORDER BY load_id, sequence""",
                (RowCallbackHandler) rs -> stops.get(rs.getObject(1, UUID.class)).add(
                        new LoadView.StopView(rs.getInt(2), rs.getString(3), rs.getString(4))),
                ids);
        List<LoadView> result = new ArrayList<>();
        for (LoadView l : loads) {
            result.add(l.withStops(List.copyOf(stops.get(l.loadId()))));
        }
        return result;
    }
}
