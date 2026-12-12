package ca.fleetops.dispatch.application;

import java.sql.SQLException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.dispatch.domain.BookingWindow;
import ca.fleetops.dispatch.domain.InvalidAssignment;
import ca.fleetops.platform.authorization.CurrentPermissions;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.platform.tenancy.application.TenantContext;

/**
 * Assigning a driver and a truck to a planned load (WF-02, #87; DSP-04, K-08; ADR-0019). One command: the
 * assignment (reserved) and its two bookings in ONE transaction. The load stays planned (CR-15). The
 * controller runs it through the idempotency contract (CR-14).
 * <p>
 * Overlaps are checked first, to give a clear answer; the exclusion constraint decides races: when two
 * saves for the same driver or truck arrive together, PostgreSQL makes the second wait for the first and
 * then refuses it (23P01). That transaction is rolled back, and {@link #explainLostRace} reads what won.
 */
@Service
public class AssignmentService {

    /** Thrown inside the transaction when the exclusion constraint refused a booking (another save won). */
    public static final class LostRace extends RuntimeException {
        private final UUID driverId;
        private final UUID truckId;
        private final String start;
        private final String end;

        LostRace(UUID driverId, UUID truckId, String start, String end) {
            super("A booking for this driver or truck was saved at the same moment");
            this.driverId = driverId;
            this.truckId = truckId;
            this.start = start;
            this.end = end;
        }
    }

    private static final String EXCLUSION_VIOLATION = "23P01";
    private static final String UNIQUE_VIOLATION = "23505";
    private static final String ONE_PER_LOAD = "load_assignment_one_current_per_load";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final CurrentPermissions permissions;
    private final LoadBoard board;
    private final ResourceAvailability availability;

    public AssignmentService(JdbcTemplate jdbc, TransactionTemplate transactions, CurrentPermissions permissions,
            LoadBoard board, ResourceAvailability availability) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.permissions = permissions;
        this.board = board;
        this.availability = availability;
    }

    /** The permission check against CURRENT roles, inside the idempotent command's transaction (FND-11). */
    public void requireMayAssign() {
        if (TenantContext.current().organization().isEmpty()) {
            throw new DispatchProblem(DispatchProblem.Kind.ORGANIZATION_REQUIRED);
        }
        if (!permissions.allow(Permission.LOADS_ASSIGN)) {
            throw new DispatchProblem(DispatchProblem.Kind.NOT_ALLOWED);
        }
    }

    /**
     * Reserves {@code driverId} and {@code truckId} for the load from {@code start} to {@code end} (local times in
     * the organization's zone). Returns the load as the board shows it.
     */
    public LoadView assign(UUID loadId, UUID driverId, UUID truckId, String start, String end) {
        UUID user = TenantContext.current().user()
                .orElseThrow(() -> new DispatchProblem(DispatchProblem.Kind.NOT_ALLOWED)).value();
        return transactions.execute(status -> {
            requireMayAssign();
            UUID organization = TenantContext.current().organization().orElseThrow().value();
            ZoneId zone = availability.timeZone();
            List<String> loadStatus = jdbc.queryForList("SELECT status FROM fleetops.freight_load WHERE id = ?", String.class, loadId);
            if (loadStatus.isEmpty()) {
                throw new DispatchProblem(DispatchProblem.Kind.NOT_FOUND);
            }
            BookingWindow window = BookingWindow.ofLocal(start, end, zone);
            Integer current = jdbc.queryForObject(
                    "SELECT count(*) FROM fleetops.load_assignment WHERE load_id = ? AND status IN ('reserved', 'active', 'completed')", Integer.class, loadId);
            if (current != null && current > 0) {
                throw new DispatchProblem(DispatchProblem.Kind.ALREADY_ASSIGNED);
            }
            String driverName = activeName("SELECT display_name FROM fleetops.driver WHERE id = ? AND status = 'active'", driverId);
            String truckUnit = activeName("SELECT unit_number FROM fleetops.truck WHERE id = ? AND status = 'active'", truckId);
            List<String> reasons = new ArrayList<>();
            for (ResourceAvailability.Conflict c : availability.conflicts(window, driverId, truckId)) {
                boolean isDriver = "driver".equals(c.resourceType());
                reasons.add(availability.sentence(c.resourceType(), isDriver ? driverName : truckUnit, c, zone));
            }
            if (!reasons.isEmpty()) {
                throw new DispatchProblem(DispatchProblem.Kind.RESOURCE_UNAVAILABLE, String.join(" ", reasons));
            }
            List<UUID> membership = jdbc.queryForList(
                    "SELECT id FROM fleetops.membership WHERE user_id = ? AND status = 'active'", UUID.class, user);
            if (membership.size() != 1) {
                throw new DispatchProblem(DispatchProblem.Kind.NOT_ALLOWED);
            }
            try {
                UUID assignment = jdbc.queryForObject("""
                        INSERT INTO fleetops.load_assignment
                            (organization_id, load_id, driver_id, truck_id, window_range, created_by_membership)
                        VALUES (?, ?, ?, ?, tstzrange(?::timestamptz, ?::timestamptz, '[)'), ?) RETURNING id""",
                        UUID.class, organization, loadId, driverId, truckId, ResourceAvailability.utc(window.start()),
                        ResourceAvailability.utc(window.end()), membership.get(0));
                jdbc.update("""
                        INSERT INTO fleetops.resource_booking (organization_id, booking_type, driver_id, truck_id, assignment_id, window_range)
                        SELECT organization_id, 'assignment', resource.driver_id, resource.truck_id, id, window_range
                        FROM fleetops.load_assignment,
                             (VALUES (?::uuid, NULL::uuid), (NULL::uuid, ?::uuid)) AS resource (driver_id, truck_id)
                        WHERE id = ?""", driverId, truckId, assignment);
            } catch (DataAccessException e) {
                String state = sqlState(e);
                if (EXCLUSION_VIOLATION.equals(state)) {
                    throw new LostRace(driverId, truckId, start, end);
                }
                if (UNIQUE_VIOLATION.equals(state) && String.valueOf(e.getMessage()).contains(ONE_PER_LOAD)) {
                    throw new DispatchProblem(DispatchProblem.Kind.ALREADY_ASSIGNED);
                }
                throw e;
            }
            return board.find(loadId).orElseThrow();
        });
    }

    /**
     * After a lost race (its transaction rolled back), reads what the winning save booked and explains it
     * as a 409, in its own read-only look at the database.
     */
    public DispatchProblem explainLostRace(LostRace race) {
        return transactions.execute(status -> {
            ZoneId zone = availability.timeZone();
            BookingWindow window = BookingWindow.ofLocal(race.start, race.end, zone);
            List<String> reasons = new ArrayList<>();
            for (ResourceAvailability.Conflict c : availability.conflicts(window, race.driverId, race.truckId)) {
                boolean isDriver = "driver".equals(c.resourceType());
                String name = activeNameOrNull(isDriver ? "SELECT display_name FROM fleetops.driver WHERE id = ?"
                        : "SELECT unit_number FROM fleetops.truck WHERE id = ?", c.resourceId());
                reasons.add(availability.sentence(c.resourceType(), name == null ? "" : name, c, zone));
            }
            return new DispatchProblem(DispatchProblem.Kind.RESOURCE_UNAVAILABLE, reasons.isEmpty()
                    ? "The driver or truck was booked by someone else at the same moment. Check availability again."
                    : String.join(" ", reasons));
        });
    }

    private String activeName(String sql, UUID id) {
        String name = id == null ? null : activeNameOrNull(sql, id);
        if (name == null) {
            throw new InvalidAssignment(InvalidAssignment.Problem.RESOURCE);
        }
        return name;
    }

    private String activeNameOrNull(String sql, UUID id) {
        List<String> found = jdbc.queryForList(sql, String.class, id);
        return found.isEmpty() ? null : found.get(0);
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
