package ca.fleetops.billing.api;

import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import ca.fleetops.billing.application.BillingProblem;
import ca.fleetops.billing.application.OrderTermsService;
import ca.fleetops.platform.authorization.Access;
import ca.fleetops.platform.authorization.AccessLevel;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.shared.idempotency.IdempotentCommands;

/** WF-04 A2.1 (#120, ADR-0024): an order's commercial terms, their versions, and amendments with a reason. */
@RestController
public class OrderTermsController {

    /**
     * A new version from the customer's current profile. {@code reason}: {@code reviewed_existing_order} for an order
     * that has no terms yet, otherwise {@code customer_profile_updated}, {@code entry_error} or {@code other} (with
     * {@code explanation}). {@code expectedVersion}: the current terms version, 0 when none.
     */
    public record AmendRequest(String reason, String explanation, Integer expectedVersion) {
    }

    private final OrderTermsService terms;
    private final IdempotentCommands commands;

    public OrderTermsController(OrderTermsService terms, IdempotentCommands commands) {
        this.terms = terms;
        this.commands = commands;
    }

    /** The order's terms, every earlier version, and what the customer's current profile would change. */
    @GetMapping("/api/v1/orders/{id}/terms")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CUSTOMERS_VIEW)
    public OrderTermsService.OrderTerms get(@PathVariable("id") UUID id) {
        return terms.get(id);
    }

    /** Appends a terms version (amendment or review). Idempotent; 409 {@code stale-version} on an old version. */
    @PostMapping("/api/v1/orders/{id}/terms")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.ORDERS_TERMS)
    public ResponseEntity<String> amend(@PathVariable("id") UUID id, @RequestBody AmendRequest request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String idempotencyKey) {
        if (request.expectedVersion() == null) {
            throw new BillingProblem(BillingProblem.Kind.VERSION_REQUIRED);
        }
        return commands.run("order.terms", idempotencyKey, request, Map.of("id", id.toString()), HttpStatus.CREATED,
                terms::requireMayAmend, () -> terms.amend(id, request.reason(), request.explanation(), request.expectedVersion()));
    }
}
