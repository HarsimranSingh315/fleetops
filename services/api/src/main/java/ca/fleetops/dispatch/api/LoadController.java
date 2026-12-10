package ca.fleetops.dispatch.api;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import ca.fleetops.dispatch.application.AssignmentService;
import ca.fleetops.dispatch.application.DeliveryService;
import ca.fleetops.dispatch.application.LoadBoard;
import ca.fleetops.dispatch.application.LoadView;
import ca.fleetops.platform.authorization.Access;
import ca.fleetops.platform.authorization.AccessLevel;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.shared.idempotency.IdempotentCommands;

/**
 * The dispatch board's loads (WF-01, #81; DSP-07 first slice). Needs an organization selected and
 * {@code loads.view} there. Another organization's load answers 404, never 403.
 */
@RestController
@RequestMapping("/api/v1/loads")
public class LoadController {

    /** WF-02: who and what, for when. {@code start} and {@code end} are local times in the organization's zone. */
    public record AssignRequest(UUID driverId, UUID truckId, String start, String end) {
    }

    /** WF-03: "arrived" or "departed", and when it happened as a local time in the organization's zone. */
    public record StopEventRequest(String type, String occurredAt) {
    }

    private final LoadBoard board;
    private final AssignmentService assignments;
    private final DeliveryService deliveries;
    private final IdempotentCommands commands;

    public LoadController(LoadBoard board, AssignmentService assignments, DeliveryService deliveries, IdempotentCommands commands) {
        this.board = board;
        this.assignments = assignments;
        this.deliveries = deliveries;
        this.commands = commands;
    }

    /** The selected organization's newest loads (at most {@value LoadBoard#LIMIT}), each with its stops. */
    @GetMapping
    @Access(value = AccessLevel.PERMISSION, permission = Permission.LOADS_VIEW)
    public List<LoadView> list() {
        return board.list();
    }

    @GetMapping("/{id}")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.LOADS_VIEW)
    public LoadView get(@PathVariable("id") UUID id) {
        return board.get(id);
    }

    /**
     * Assigns a driver and a truck to the load for a window (WF-02, #87): the one WF-02 command. Idempotent
     * (CR-14): needs an {@code Idempotency-Key}; a retry with the same key gets the first answer. Answers 201 with
     * the load as the board shows it (still planned, now with its assignment); 409 with a plain-English reason
     * when the driver or truck is taken or out of service in that window.
     */
    @PostMapping("/{id}/assignment")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.LOADS_ASSIGN)
    public ResponseEntity<String> assign(@PathVariable("id") UUID id, @RequestBody AssignRequest request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String idempotencyKey) {
        try {
            return commands.run("load.assign", idempotencyKey, request, Map.of("id", id.toString()), HttpStatus.CREATED,
                    assignments::requireMayAssign,
                    () -> assignments.assign(id, request.driverId(), request.truckId(), request.start(), request.end()));
        } catch (AssignmentService.LostRace race) {
            throw assignments.explainLostRace(race);
        }
    }

    /**
     * Dispatches a planned, assigned load (WF-03, #91): the load becomes dispatched and its assignment active.
     * Idempotent (CR-14). 409 {@code not-assigned} without a driver and truck, {@code invalid-transition} when
     * the load isn't planned.
     */
    @PostMapping("/{id}/dispatch")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.LOADS_DISPATCH)
    public ResponseEntity<String> dispatch(@PathVariable("id") UUID id,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String idempotencyKey) {
        return commands.run("load.dispatch", idempotencyKey, Map.of(), Map.of("id", id.toString()), HttpStatus.OK,
                deliveries::requireMayDispatch, () -> deliveries.dispatch(id));
    }

    /**
     * Records arriving at or departing from a stop (WF-03, #91; DSP-10 office side). Only the next event in
     * sequence is accepted. Departing the first stop makes the load in transit; departing the last, delivered.
     * Idempotent (CR-14).
     */
    @PostMapping("/{id}/stops/{stopId}/events")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.LOADS_DISPATCH)
    public ResponseEntity<String> recordEvent(@PathVariable("id") UUID id, @PathVariable("stopId") UUID stopId,
            @RequestBody StopEventRequest request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String idempotencyKey) {
        return commands.run("stop.event", idempotencyKey, request, Map.of("id", id.toString(), "stopId", stopId.toString()),
                HttpStatus.CREATED, deliveries::requireMayDispatch,
                () -> deliveries.recordEvent(id, stopId, request.type(), request.occurredAt()));
    }
}
