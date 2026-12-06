package ca.fleetops.dispatch.application;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.dispatch.domain.NewOrder;
import ca.fleetops.platform.authorization.CurrentPermissions;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.platform.tenancy.application.TenantContext;

/**
 * Creating an order (WF-01, ADR-0009). One command, {@code createOrderWithLoad}: the order (confirmed), its
 * one load (planned) and its stops, in ONE transaction, so there is never an order without its load. The
 * controller runs it through the idempotency contract (CR-14), so a retry with the same key returns the
 * first answer and creates nothing more. The database records {@code order.created} in the audit log in
 * the same transaction (V202612061400).
 */
@Service
public class OrderService {

    private static final String UNIQUE_VIOLATION = "23505";
    private static final String REFERENCE_INDEX = "freight_order_reference_unique";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final CurrentPermissions permissions;
    private final LoadBoard board;

    public OrderService(JdbcTemplate jdbc, TransactionTemplate transactions, CurrentPermissions permissions, LoadBoard board) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.permissions = permissions;
        this.board = board;
    }

    /**
     * The permission check against the caller's CURRENT roles. Runs inside the idempotent command's
     * transaction, before a stored response is returned or the command runs (FND-11).
     */
    public void requireMayCreate() {
        requireOrganization();
        if (!permissions.allow(Permission.ORDERS_CREATE)) {
            throw new DispatchProblem(DispatchProblem.Kind.NOT_ALLOWED);
        }
    }

    /** Creates the order, its load and its stops; returns the load as the board shows it. */
    public LoadView createOrderWithLoad(NewOrder order) {
        UUID organization = requireOrganization();
        UUID user = TenantContext.current().user()
                .orElseThrow(() -> new DispatchProblem(DispatchProblem.Kind.NOT_ALLOWED)).value();
        return transactions.execute(status -> {
            requireMayCreate();
            List<UUID> membership = jdbc.queryForList(
                    "SELECT id FROM fleetops.membership WHERE user_id = ? AND status = 'active'", UUID.class, user);
            if (membership.size() != 1) {
                throw new DispatchProblem(DispatchProblem.Kind.NOT_ALLOWED);
            }
            Integer taken = jdbc.queryForObject(
                    "SELECT count(*) FROM fleetops.freight_order WHERE lower(reference) = lower(?)", Integer.class,
                    order.reference());
            if (taken != null && taken > 0) {
                throw new DispatchProblem(DispatchProblem.Kind.REFERENCE_TAKEN);
            }
            UUID orderId;
            try {
                orderId = jdbc.queryForObject("""
                        INSERT INTO fleetops.freight_order (organization_id, reference, created_by_membership)
                        VALUES (?, ?, ?) RETURNING id""", UUID.class, organization, order.reference(), membership.get(0));
            } catch (DataAccessException e) {
                // Two people saving the same reference at the same moment: the unique index decides.
                if (UNIQUE_VIOLATION.equals(sqlState(e)) && String.valueOf(e.getMessage()).contains(REFERENCE_INDEX)) {
                    throw new DispatchProblem(DispatchProblem.Kind.REFERENCE_TAKEN);
                }
                throw e;
            }
            UUID loadId = jdbc.queryForObject("""
                    INSERT INTO fleetops.freight_load (organization_id, order_id) VALUES (?, ?) RETURNING id""",
                    UUID.class, organization, orderId);
            for (int i = 0; i < order.stops().size(); i++) {
                NewOrder.NewStop stop = order.stops().get(i);
                jdbc.update("""
                        INSERT INTO fleetops.load_stop (organization_id, load_id, sequence, stop_type, location_label)
                        VALUES (?, ?, ?, ?, ?)""", organization, loadId, i + 1, stop.type().code(), stop.locationLabel());
            }
            return board.find(loadId).orElseThrow();
        });
    }

    private static UUID requireOrganization() {
        return TenantContext.current().organization()
                .orElseThrow(() -> new DispatchProblem(DispatchProblem.Kind.ORGANIZATION_REQUIRED)).value();
    }

    private static String sqlState(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }
}
