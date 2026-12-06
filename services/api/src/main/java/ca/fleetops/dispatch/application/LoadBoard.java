package ca.fleetops.dispatch.application;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.platform.authorization.CurrentPermissions;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.platform.tenancy.application.TenantContext;

/**
 * The dispatch board for WF-01 (DSP-07, first slice): the selected organization's loads, newest first, with
 * their order's reference and their stops. Row-level security limits every query to the selected
 * organization, so another organization's load is simply not found (404). No filters, search or paging yet.
 */
@Service
public class LoadBoard {

    /** The board shows at most this many loads, newest first (enough for the local demo; paging later). */
    public static final int LIMIT = 200;

    private static final String LOADS = """
            SELECT l.id, l.status, o.id, o.reference, o.status, l.created_at
            FROM fleetops.freight_load l
            JOIN fleetops.freight_order o ON o.organization_id = l.organization_id AND o.id = l.order_id
            """;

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
            return withStops(jdbc.query(LOADS + " ORDER BY l.created_at DESC, l.id LIMIT " + LIMIT,
                    (rs, n) -> new LoadView(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
                            rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant(), List.of())));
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
        List<LoadView> found = withStops(jdbc.query(LOADS + " WHERE l.id = ?",
                (rs, n) -> new LoadView(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
                        rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant(), List.of()), loadId));
        return found.stream().findFirst();
    }

    private void requireMayView() {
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
            result.add(new LoadView(l.loadId(), l.status(), l.orderId(), l.orderReference(), l.orderStatus(), l.createdAt(),
                    List.copyOf(stops.get(l.loadId()))));
        }
        return result;
    }
}
