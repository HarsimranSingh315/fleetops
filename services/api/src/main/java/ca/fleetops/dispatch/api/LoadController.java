package ca.fleetops.dispatch.api;

import java.util.List;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import ca.fleetops.dispatch.application.LoadBoard;
import ca.fleetops.dispatch.application.LoadView;
import ca.fleetops.platform.authorization.Access;
import ca.fleetops.platform.authorization.AccessLevel;
import ca.fleetops.platform.authorization.Permission;

/**
 * The dispatch board's loads (WF-01, #81; DSP-07 first slice). Needs an organization selected and
 * {@code loads.view} there. Another organization's load answers 404, never 403.
 */
@RestController
@RequestMapping("/api/v1/loads")
public class LoadController {

    private final LoadBoard board;

    public LoadController(LoadBoard board) {
        this.board = board;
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
}
