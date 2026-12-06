package ca.fleetops.dispatch.api;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import ca.fleetops.dispatch.application.OrderService;
import ca.fleetops.dispatch.domain.NewOrder;
import ca.fleetops.platform.authorization.Access;
import ca.fleetops.platform.authorization.AccessLevel;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.shared.idempotency.IdempotentCommands;

/**
 * Freight orders (WF-01, #81; ADR-0009). Needs an organization selected with the
 * {@code FleetOps-Organization} header and {@code orders.create} there.
 */
@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {

    /** A stop as entered: {@code type} is "pickup" or "delivery"; the order of the list is the route. */
    public record StopRequest(String type, String locationLabel) {
    }

    public record CreateOrderRequest(String reference, List<StopRequest> stops) {
    }

    private final OrderService orders;
    private final IdempotentCommands commands;

    public OrderController(OrderService orders, IdempotentCommands commands) {
        this.orders = orders;
        this.commands = commands;
    }

    /**
     * Creates the order, its load and its stops in one save (the one WF-01 command). Idempotent (CR-14):
     * needs an {@code Idempotency-Key} header; a retry with the same key and request gets the first answer
     * again and creates nothing. Answers 201 with the load as the board shows it.
     */
    @PostMapping
    @Access(value = AccessLevel.PERMISSION, permission = Permission.ORDERS_CREATE)
    public ResponseEntity<String> create(@RequestBody CreateOrderRequest request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String idempotencyKey) {
        List<StopRequest> stops = request.stops() == null ? null : request.stops();
        NewOrder order = NewOrder.of(request.reference(),
                stops == null ? null : stops.stream().map(s -> s == null ? null : s.type()).toList(),
                stops == null ? null : stops.stream().map(s -> s == null ? null : s.locationLabel()).toList());
        return commands.run("order.create", idempotencyKey, request, Map.of(), HttpStatus.CREATED,
                orders::requireMayCreate,
                () -> orders.createOrderWithLoad(order));
    }
}
