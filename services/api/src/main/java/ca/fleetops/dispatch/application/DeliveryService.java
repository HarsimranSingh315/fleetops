package ca.fleetops.dispatch.application;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.dispatch.domain.EnteredTime;
import ca.fleetops.dispatch.domain.InvalidEvent;
import ca.fleetops.platform.authorization.CurrentPermissions;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.platform.tenancy.application.TenantContext;

/**
 * WF-03 slice A (#91; DSP-05 via CR-29, DSP-10 office side, CR-15): dispatch an assigned load, then record
 * arriving at and departing from each stop. Each command runs in one transaction with the load row locked, so
 * two people recording at the same moment can't skip a step; the controller adds the idempotency contract
 * (CR-14). The database checks the transition table again and writes the history and the audit events.
 * <ul>
 *   <li>Dispatch: planned load with a reserved assignment, to dispatched; the assignment becomes active.</li>
 *   <li>Departing the first stop makes the load in transit; departing the last stop makes it delivered.</li>
 * </ul>
 */
@Service
public class DeliveryService {

    /** An event may be entered up to this far ahead of now (clocks differ a little); the database allows 10 minutes. */
    static final Duration FUTURE_ALLOWANCE = Duration.ofMinutes(5);

    private static final String UNIQUE_VIOLATION = "23505";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final CurrentPermissions permissions;
    private final LoadBoard board;

    public DeliveryService(JdbcTemplate jdbc, TransactionTemplate transactions, CurrentPermissions permissions, LoadBoard board) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.permissions = permissions;
        this.board = board;
    }

    /** The permission check against CURRENT roles, inside the idempotent command's transaction. */
    public void requireMayDispatch() {
        if (TenantContext.current().organization().isEmpty()) {
            throw new DispatchProblem(DispatchProblem.Kind.ORGANIZATION_REQUIRED);
        }
        if (!permissions.allow(Permission.LOADS_DISPATCH)) {
            throw new DispatchProblem(DispatchProblem.Kind.NOT_ALLOWED);
        }
    }

    /** Dispatches a planned, assigned load. Returns the load as the board shows it. */
    public LoadView dispatch(UUID loadId) {
        return transactions.execute(status -> {
            requireMayDispatch();
            String current = lockedStatus(loadId);
            if (!"planned".equals(current)) {
                throw new DispatchProblem(DispatchProblem.Kind.INVALID_TRANSITION, "This load is already " + statusWords(current) + ".");
            }
            int reserved = jdbc.update(
                    "UPDATE fleetops.load_assignment SET status = 'active', updated_at = now(), version = version + 1 "
                            + "WHERE load_id = ? AND status = 'reserved'", loadId);
            if (reserved != 1) {
                throw new DispatchProblem(DispatchProblem.Kind.NOT_ASSIGNED);
            }
            setStatus(loadId, "dispatched");
            return board.find(loadId).orElseThrow();
        });
    }

    /**
     * Records that the load arrived at or departed from one of its stops, at {@code occurredAt} (a local time in
     * the organization's zone). Only the next event in sequence is accepted.
     */
    public LoadView recordEvent(UUID loadId, UUID stopId, String eventType, String occurredAt) {
        UUID user = TenantContext.current().user()
                .orElseThrow(() -> new DispatchProblem(DispatchProblem.Kind.NOT_ALLOWED)).value();
        if (!"arrived".equals(eventType) && !"departed".equals(eventType)) {
            throw new InvalidEvent(InvalidEvent.Problem.TYPE);
        }
        return transactions.execute(status -> {
            requireMayDispatch();
            UUID organization = TenantContext.current().organization().orElseThrow().value();
            String current = lockedStatus(loadId);
            if ("planned".equals(current)) {
                throw new DispatchProblem(DispatchProblem.Kind.INVALID_TRANSITION, "Dispatch this load first.");
            }
            if ("delivered".equals(current)) {
                throw new DispatchProblem(DispatchProblem.Kind.INVALID_TRANSITION, "This load is already delivered.");
            }
            LoadView load = board.find(loadId).orElseThrow(() -> new DispatchProblem(DispatchProblem.Kind.NOT_FOUND));
            LoadView.StopView stop = load.stops().stream().filter(s -> s.stopId().equals(stopId)).findFirst()
                    .orElseThrow(() -> new DispatchProblem(DispatchProblem.Kind.NOT_FOUND));
            LoadView.NextEventView next = load.nextEvent();
            if (next == null || !next.stopId().equals(stopId) || !next.eventType().equals(eventType)) {
                throw new DispatchProblem(DispatchProblem.Kind.EVENT_OUT_OF_ORDER,
                        next == null ? "Every stop is already recorded." : "Next is: " + describe(next) + ".");
            }
            ZoneId zone = ZoneId.of(jdbc.queryForObject(
                    "SELECT time_zone FROM fleetops.organization WHERE id = fleetops.current_org_id()", String.class));
            Instant when = EnteredTime.parse(occurredAt, zone);
            if (when.isAfter(Instant.now().plus(FUTURE_ALLOWANCE))) {
                throw new InvalidEvent(InvalidEvent.Problem.IN_FUTURE);
            }
            List<Timestamp> latest = jdbc.queryForList(
                    "SELECT max(occurred_at) FROM fleetops.stop_event WHERE load_id = ?", Timestamp.class, loadId);
            if (!latest.isEmpty() && latest.get(0) != null && when.isBefore(latest.get(0).toInstant())) {
                throw new InvalidEvent(InvalidEvent.Problem.BEFORE_PREVIOUS);
            }
            List<UUID> membership = jdbc.queryForList(
                    "SELECT id FROM fleetops.membership WHERE user_id = ? AND status = 'active'", UUID.class, user);
            if (membership.size() != 1) {
                throw new DispatchProblem(DispatchProblem.Kind.NOT_ALLOWED);
            }
            try {
                jdbc.update("""
                        INSERT INTO fleetops.stop_event (organization_id, load_id, stop_id, event_type, occurred_at, recorded_by_membership)
                        VALUES (?, ?, ?, ?, ?::timestamptz, ?)""",
                        organization, loadId, stopId, eventType, ResourceAvailability.utc(when), membership.get(0));
            } catch (DataAccessException e) {
                if (UNIQUE_VIOLATION.equals(sqlState(e))) {
                    throw new DispatchProblem(DispatchProblem.Kind.EVENT_OUT_OF_ORDER, "This event is already recorded.");
                }
                throw e;
            }
            if ("departed".equals(eventType)) {
                int last = load.stops().get(load.stops().size() - 1).sequence();
                if (stop.sequence() == 1 && "dispatched".equals(current)) {
                    setStatus(loadId, "in_transit");
                } else if (stop.sequence() == last && "in_transit".equals(current)) {
                    setStatus(loadId, "delivered");
                }
            }
            return board.find(loadId).orElseThrow();
        });
    }

    /** The load's status, with its row locked for this transaction; NOT_FOUND for another organization's load. */
    private String lockedStatus(UUID loadId) {
        List<String> found = jdbc.queryForList("SELECT status FROM fleetops.freight_load WHERE id = ? FOR UPDATE", String.class, loadId);
        if (found.isEmpty()) {
            throw new DispatchProblem(DispatchProblem.Kind.NOT_FOUND);
        }
        return found.get(0);
    }

    private void setStatus(UUID loadId, String status) {
        jdbc.update("UPDATE fleetops.freight_load SET status = ?, updated_at = now(), version = version + 1 WHERE id = ?", status, loadId);
    }

    static String statusWords(String status) {
        return switch (status) {
            case "in_transit" -> "in transit";
            default -> status;
        };
    }

    static String describe(LoadView.NextEventView next) {
        return ("arrived".equals(next.eventType()) ? "arrival at stop " : "departure from stop ") + next.sequence()
                + " (" + next.stopType() + ")";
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
