package ca.fleetops.billing.api;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import ca.fleetops.billing.application.BillingProblem;
import ca.fleetops.billing.application.BillingReadiness;
import ca.fleetops.platform.authorization.Access;
import ca.fleetops.platform.authorization.AccessLevel;
import ca.fleetops.platform.authorization.Permission;

/** WF-04 A1 (#103): the read-only "ready to bill" queue (FIN-02). */
@RestController
public class BillingController {

    private final BillingReadiness readiness;

    public BillingController(BillingReadiness readiness) {
        this.readiness = readiness;
    }

    /** Delivered loads with their readiness checks, oldest delivery first. {@code page} starts at 0; {@code size} 1 to 200. */
    @GetMapping("/api/v1/billing/readiness")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.BILLING_READ)
    public BillingReadiness.Page readiness(@RequestParam(value = "page", defaultValue = "0") String page,
            @RequestParam(value = "size", defaultValue = "" + BillingReadiness.DEFAULT_SIZE) String size) {
        return readiness.page(number(page), number(size));
    }

    private static int number(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new BillingProblem(BillingProblem.Kind.INVALID_PAGE);
        }
    }
}
