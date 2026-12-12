package ca.fleetops.billing.api;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import ca.fleetops.billing.application.BillingProblem;
import ca.fleetops.billing.application.CustomerService;
import ca.fleetops.billing.domain.CustomerProfile;
import ca.fleetops.platform.authorization.Access;
import ca.fleetops.platform.authorization.AccessLevel;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.shared.idempotency.IdempotentCommands;

/** WF-04 A2 (#113): customer billing profiles and the customer paying for an order. */
@RestController
public class CustomerController {

    /**
     * A profile as entered. Only {@code legalName} is required. {@code version} is required for an update.
     * {@code confirmDuplicate} saves even when a similar customer exists (after the person reviewed the matches).
     */
    public record CustomerRequest(String legalName, String operatingName, String reference, String customerType, String billingEmail,
            String apContactName, String apContactPhone, String addressLine1, String addressLine2, String city, String region,
            String postalCode, String country, String billingCurrency, Integer paymentTermsDays, List<String> requiredDocuments,
            String billingInstructions, String status, Integer version, Boolean confirmDuplicate) {

        CustomerProfile profile() {
            return CustomerProfile.of(legalName, operatingName, reference, customerType, billingEmail, apContactName, apContactPhone,
                    addressLine1, addressLine2, city, region, postalCode, country, billingCurrency, paymentTermsDays, requiredDocuments,
                    billingInstructions, status);
        }

        boolean confirmed() {
            return Boolean.TRUE.equals(confirmDuplicate);
        }
    }

    /**
     * {@code expectedTermsVersion} is needed only to change a customer already set (an amendment, WF-04 A2.1): the
     * order's current terms version, 0 when it has none.
     */
    public record OrderCustomerRequest(UUID customerId, Integer expectedTermsVersion) {
    }

    private final CustomerService customers;
    private final IdempotentCommands commands;

    public CustomerController(CustomerService customers, IdempotentCommands commands) {
        this.customers = customers;
        this.commands = commands;
    }

    /** Customers by legal name, a page at a time; {@code q} searches the names and the reference. */
    @GetMapping("/api/v1/customers")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CUSTOMERS_VIEW)
    public CustomerService.Page list(@RequestParam(value = "q", required = false) String q,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "page", defaultValue = "0") String page, @RequestParam(value = "size", defaultValue = "50") String size) {
        return customers.list(q, status, number(page), number(size));
    }

    @GetMapping("/api/v1/customers/{id}")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CUSTOMERS_VIEW)
    public CustomerService.CustomerView get(@PathVariable("id") UUID id) {
        return customers.get(id);
    }

    /** Creates a profile. Idempotent (CR-14). A possible duplicate answers 409 with the matches unless confirmed. */
    @PostMapping("/api/v1/customers")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CUSTOMERS_MANAGE)
    public ResponseEntity<String> create(@RequestBody CustomerRequest request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String idempotencyKey) {
        CustomerProfile profile = request.profile();
        return commands.run("customer.create", idempotencyKey, request, Map.of(), HttpStatus.CREATED, customers::requireMayManage,
                () -> customers.create(profile, request.confirmed()));
    }

    /** Replaces a profile. Needs the {@code version} it was read at (409 {@code stale-version} otherwise). Idempotent. */
    @PutMapping("/api/v1/customers/{id}")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CUSTOMERS_MANAGE)
    public ResponseEntity<String> update(@PathVariable("id") UUID id, @RequestBody CustomerRequest request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String idempotencyKey) {
        CustomerProfile profile = request.profile();
        if (request.version() == null) {
            throw new BillingProblem(BillingProblem.Kind.VERSION_REQUIRED);
        }
        return commands.run("customer.update", idempotencyKey, request, Map.of("id", id.toString()), HttpStatus.OK,
                customers::requireMayManage, () -> customers.update(id, profile, request.version(), request.confirmed()));
    }

    @GetMapping("/api/v1/orders/{id}/customer")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.CUSTOMERS_VIEW)
    public CustomerService.OrderCustomer orderCustomer(@PathVariable("id") UUID id) {
        return customers.orderCustomer(id);
    }

    /**
     * Sets which (active) customer pays for an order; the first time, its commercial terms version 1 is captured.
     * Changing it later is an amendment ({@code orders.terms} and {@code expectedTermsVersion}). Idempotent.
     */
    @PutMapping("/api/v1/orders/{id}/customer")
    @Access(value = AccessLevel.PERMISSION, permission = Permission.ORDERS_CUSTOMER)
    public ResponseEntity<String> setOrderCustomer(@PathVariable("id") UUID id, @RequestBody OrderCustomerRequest request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String idempotencyKey) {
        if (request.customerId() == null) {
            throw new BillingProblem(BillingProblem.Kind.CUSTOMER_NOT_FOUND);
        }
        return commands.run("order.customer", idempotencyKey, request, Map.of("id", id.toString()), HttpStatus.OK,
                customers::requireMaySetOrderCustomer, () -> customers.setOrderCustomer(id, request.customerId(), request.expectedTermsVersion()));
    }

    private static int number(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new BillingProblem(BillingProblem.Kind.INVALID_PAGE);
        }
    }
}
