package ca.fleetops.dispatch.api;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import ca.fleetops.dispatch.application.ResourceAvailability;
import ca.fleetops.platform.authorization.Access;
import ca.fleetops.platform.authorization.AccessLevel;
import ca.fleetops.platform.authorization.Permission;

/**
 * Drivers and trucks for the assignment panel (WF-02, #87). Needs an organization selected and
 * {@code loads.view} there. Drivers and trucks themselves are added by the operator's seed script for now.
 */
@RestController
@RequestMapping("/api/v1/resources")
public class ResourceController {

    private final ResourceAvailability availability;

    public ResourceController(ResourceAvailability availability) {
        this.availability = availability;
    }

    /**
     * Every active driver and truck with {@code available}, {@code busy} or {@code out_of_service} for the window,
     * and the reason. {@code start} and {@code end} are local times (for example {@code 2027-03-02T10:00}) in the
     * organization's time zone, which the answer names.
     */
    @GetMapping("/availability")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.LOADS_VIEW)
    public ResourceAvailability.AvailabilityView availability(@RequestParam(value = "start", required = false) String start,
            @RequestParam(value = "end", required = false) String end) {
        return availability.check(start, end);
    }
}
