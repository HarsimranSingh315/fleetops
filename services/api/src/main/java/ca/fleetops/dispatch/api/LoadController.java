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

    private final LoadBoard board;
    private final AssignmentService assignments;
    private final IdempotentCommands commands;

    public LoadController(LoadBoard board, AssignmentService assignments, IdempotentCommands commands) {
        this.board = board;
        this.assignments = assignments;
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
}
