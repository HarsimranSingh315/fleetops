package ca.fleetops.billing.application;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.billing.domain.CustomerProfile;
import ca.fleetops.billing.domain.Readiness;
import ca.fleetops.dispatch.application.LoadBoard;
import ca.fleetops.dispatch.domain.ShownTime;
import ca.fleetops.documents.application.DocumentService;
import ca.fleetops.platform.authorization.CurrentPermissions;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.platform.tenancy.application.TenantContext;

/**
 * The "ready to bill" queue, read-only (WF-04 A1, #103; FIN-02). Every delivered load of the selected
 * organization with its readiness checks, oldest delivery first, a page at a time. Reads the dispatch and
 * documents modules only through their public application services.
 */
@Service
public class BillingReadiness {

    public static final int DEFAULT_SIZE = 50;
    public static final int MAX_SIZE = 200;

    /**
     * One load in the queue. {@code delivered} is the delivery time as text with its UTC offset;
     * {@code waitingHours} is the whole hours since then (the delivery-to-invoice clock).
     */
    public record Item(UUID loadId, String orderReference, Instant deliveredAt, String delivered, long waitingHours,
            Integer podVersion, UUID customerId, String customerName, String billingCurrency, Integer termsVersion, boolean ready,
            List<Readiness.Check> checks) {
    }

    /**
     * A page of the queue. {@code amounts} holds totals per currency (CAD and USD never added together, CR-17)
     * once charges exist (WF-04 A3); empty until then.
     */
    public record Page(int page, int size, int total, List<Item> items, List<Object> amounts) {
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final CurrentPermissions permissions;
    private final LoadBoard loads;
    private final DocumentService documents;
    private final CustomerService customers;
    private final OrderTermsService terms;

    public BillingReadiness(JdbcTemplate jdbc, TransactionTemplate transactions, CurrentPermissions permissions, LoadBoard loads,
            DocumentService documents, CustomerService customers, OrderTermsService terms) {
        this.customers = customers;
        this.terms = terms;
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.permissions = permissions;
        this.loads = loads;
        this.documents = documents;
    }

    public Page page(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_SIZE) {
            throw new BillingProblem(BillingProblem.Kind.INVALID_PAGE);
        }
        return transactions.execute(status -> {
            if (TenantContext.current().organization().isEmpty()) {
                throw new BillingProblem(BillingProblem.Kind.ORGANIZATION_REQUIRED);
            }
            if (!permissions.allow(Permission.BILLING_READ)) {
                throw new BillingProblem(BillingProblem.Kind.NOT_ALLOWED);
            }
            ZoneId zone = ZoneId.of(jdbc.queryForObject(
                    "SELECT time_zone FROM fleetops.organization WHERE id = fleetops.current_org_id()", String.class));
            int total = loads.deliveredCount();
            List<LoadBoard.DeliveredLoad> delivered = loads.delivered((int) Math.min((long) page * size, Integer.MAX_VALUE), size);
            Map<UUID, Integer> pods = documents.latestPodVersions(delivered.stream().map(LoadBoard.DeliveredLoad::loadId).toList());
            List<UUID> orders = delivered.stream().map(LoadBoard.DeliveredLoad::orderId).distinct().toList();
            Map<UUID, CustomerService.CustomerView> payers = customers.customersOfOrders(orders);
            Map<UUID, OrderTermsService.Facts> orderTerms = terms.factsOfOrders(orders);
            Instant now = Instant.now();
            List<Item> items = delivered.stream().map(d -> {
                Integer pod = pods.get(d.loadId());
                CustomerService.CustomerView c = payers.get(d.orderId());
                OrderTermsService.Facts f = orderTerms.get(d.orderId());
                OrderTermsService.TermsVersion t = f == null ? null : f.current();
                // Contact details come from the live profile; commercial terms only from the order's own terms (ADR-0024).
                Readiness.Result result = Readiness.of(pod, c == null ? null : new Readiness.CustomerFacts(
                        CustomerProfile.missingForBilling(c.billingEmail(), c.addressLine1(), c.city(), c.region(), c.postalCode(), c.country()),
                        t == null ? null : t.paymentTermsDays(), t == null ? null : t.billingCurrency(),
                        t == null ? List.of() : t.requiredDocuments(), t == null, f == null ? List.of() : f.differingFields()));
                long waiting = Math.max(0, Duration.between(d.deliveredAt(), now).toHours());
                return new Item(d.loadId(), d.orderReference(), d.deliveredAt(), ShownTime.at(d.deliveredAt(), zone), waiting, pod,
                        c == null ? null : c.customerId(), c == null ? null : c.legalName(), t == null ? null : t.billingCurrency(),
                        t == null ? null : t.version(), result.ready(), result.checks());
            }).toList();
            return new Page(page, size, total, items, List.of());
        });
    }
}
