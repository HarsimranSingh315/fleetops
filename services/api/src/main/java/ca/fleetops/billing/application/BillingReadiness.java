package ca.fleetops.billing.application;

import java.math.BigDecimal;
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
import ca.fleetops.platform.authorization.RolePermissions;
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
            List<CheckView> checks, List<Amount> amounts) {
    }

    /**
     * One check, made actionable (A3b, #135). {@code chargeIds} are the affected charges (when the check is about
     * charges); {@code responsibleRoles} are the roles whose permissions can resolve it (from the permission matrix);
     * {@code nextActions} are the actions that resolve it, and {@code permittedActions} those the caller may take now.
     */
    public record CheckView(Readiness.Code code, Readiness.State state, List<String> details, List<UUID> chargeIds,
            List<String> responsibleRoles, List<String> nextActions, List<String> permittedActions) {
    }

    /** Charge totals in one currency, exact to the cent, as text. Currencies are never added together (CR-17). */
    public record Amount(String currency, String approved, String pending) {
    }

    /**
     * A page of the queue. {@code amounts} holds the page's charge totals per currency (CAD and USD never added
     * together, CR-17).
     */
    public record Page(int page, int size, int total, List<Item> items, List<Amount> amounts) {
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
            Map<UUID, List<OpenCharge>> openCharges = openCharges(delivered.stream().map(LoadBoard.DeliveredLoad::loadId).toList());
            java.util.Map<String, BigDecimal[]> pageTotals = new java.util.TreeMap<>();
            Instant now = Instant.now();
            List<Item> items = delivered.stream().map(d -> {
                Integer pod = pods.get(d.loadId());
                CustomerService.CustomerView c = payers.get(d.orderId());
                OrderTermsService.Facts f = orderTerms.get(d.orderId());
                OrderTermsService.TermsVersion t = f == null ? null : f.current();
                // Contact details come from the live profile; commercial terms only from the order's own terms (ADR-0024).
                List<OpenCharge> loadCharges = openCharges.getOrDefault(d.loadId(), List.of());
                String currency = t == null ? null : t.billingCurrency();
                Readiness.Result result = Readiness.of(pod, c == null ? null : new Readiness.CustomerFacts(
                        CustomerProfile.missingForBilling(c.billingEmail(), c.addressLine1(), c.city(), c.region(), c.postalCode(), c.country()),
                        t == null ? null : t.paymentTermsDays(), currency,
                        t == null ? List.of() : t.requiredDocuments(), t == null, f == null ? List.of() : f.differingFields()),
                        chargeFacts(loadCharges, currency));
                List<Amount> amounts = totals(loadCharges);
                for (OpenCharge oc : loadCharges) {
                    BigDecimal[] sum = pageTotals.computeIfAbsent(oc.currency(), k -> zeros());
                    sum[oc.status().equals("approved") ? 0 : 1] = sum[oc.status().equals("approved") ? 0 : 1].add(oc.amount());
                }
                long waiting = Math.max(0, Duration.between(d.deliveredAt(), now).toHours());
                return new Item(d.loadId(), d.orderReference(), d.deliveredAt(), ShownTime.at(d.deliveredAt(), zone), waiting, pod,
                        c == null ? null : c.customerId(), c == null ? null : c.legalName(), t == null ? null : t.billingCurrency(),
                        t == null ? null : t.version(), result.ready(), result.checks().stream().map(this::actionable).toList(), amounts);
            }).toList();
            List<Amount> amounts = pageTotals.entrySet().stream()
                    .map(e -> new Amount(e.getKey(), e.getValue()[0].toPlainString(), e.getValue()[1].toPlainString())).toList();
            return new Page(page, size, total, items, amounts);
        });
    }

    // ---- A3b: charges (#135) -------------------------------------------------------------------------

    /** Types that need evidence before billing (ADR-0023 §3: lumper receipt; "other" always). Carrier validation pending. */
    static final java.util.Set<String> EVIDENCE_REQUIRED = java.util.Set.of("lumper", "other");

    /** A proposed or approved charge of a delivered load. Rejected, withdrawn and voided are never read here. */
    record OpenCharge(UUID loadId, UUID chargeId, String type, BigDecimal amount, String currency, String status, boolean hasEvidence) {
    }

    private Map<UUID, List<OpenCharge>> openCharges(List<UUID> loadIds) {
        Map<UUID, List<OpenCharge>> found = new java.util.HashMap<>();
        if (loadIds.isEmpty()) {
            return found;
        }
        String ids = "{" + String.join(",", loadIds.stream().map(UUID::toString).toList()) + "}";
        jdbc.query("""
                SELECT load_id, id, charge_type, amount, currency, status, evidence_id IS NOT NULL
                FROM fleetops.charge WHERE load_id = ANY (?::uuid[]) AND status IN ('proposed', 'approved') ORDER BY load_id, id
                """, (org.springframework.jdbc.core.RowCallbackHandler) rs -> found.computeIfAbsent(rs.getObject(1, UUID.class),
                        k -> new java.util.ArrayList<>()).add(new OpenCharge(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getBigDecimal(4), rs.getString(5), rs.getString(6), rs.getBoolean(7))), ids);
        return found;
    }

    /**
     * The charge facts for one load. {@code currency} is the order terms' currency; when it isn't known, currency can't
     * be checked here (the customer and terms checks already block the load).
     */
    static Readiness.ChargeFacts chargeFacts(List<OpenCharge> charges, String currency) {
        boolean lineHaul = charges.stream().anyMatch(c -> c.type().equals("line_haul") && c.status().equals("approved")
                && (currency == null || c.currency().equals(currency)));
        List<String> pending = charges.stream().filter(c -> c.status().equals("proposed")).map(c -> c.chargeId().toString()).toList();
        List<String> mismatch = currency == null ? List.of()
                : charges.stream().filter(c -> !c.currency().equals(currency)).map(c -> c.chargeId().toString()).toList();
        List<String> evidence = charges.stream().filter(c -> EVIDENCE_REQUIRED.contains(c.type()) && !c.hasEvidence())
                .map(c -> c.chargeId().toString()).toList();
        return new Readiness.ChargeFacts(lineHaul, pending, mismatch, evidence);
    }

    private static List<Amount> totals(List<OpenCharge> charges) {
        java.util.Map<String, BigDecimal[]> sums = new java.util.TreeMap<>();
        for (OpenCharge c : charges) {
            BigDecimal[] sum = sums.computeIfAbsent(c.currency(), k -> zeros());
            int slot = c.status().equals("approved") ? 0 : 1;
            sum[slot] = sum[slot].add(c.amount());
        }
        return sums.entrySet().stream().map(e -> new Amount(e.getKey(), e.getValue()[0].toPlainString(), e.getValue()[1].toPlainString()))
                .toList();
    }

    private static BigDecimal[] zeros() {
        return new BigDecimal[] {BigDecimal.ZERO.setScale(2), BigDecimal.ZERO.setScale(2)};
    }

    /** Action name -> the permission that allows it. The roles are read from the permission matrix, never written twice. */
    private static final Map<String, Permission> ACTIONS = Map.ofEntries(
            Map.entry("upload_pod", Permission.LOADS_DISPATCH),
            Map.entry("set_order_customer", Permission.ORDERS_CUSTOMER),
            Map.entry("update_customer", Permission.CUSTOMERS_MANAGE),
            Map.entry("review_order_terms", Permission.ORDERS_TERMS),
            Map.entry("amend_order_terms", Permission.ORDERS_TERMS),
            Map.entry("propose_charge", Permission.CHARGES_PROPOSE),
            Map.entry("update_charge", Permission.CHARGES_PROPOSE),
            Map.entry("withdraw_charge", Permission.CHARGES_PROPOSE),
            Map.entry("approve_charge", Permission.CHARGES_APPROVE),
            Map.entry("reject_charge", Permission.CHARGES_APPROVE),
            Map.entry("void_charge", Permission.CHARGES_APPROVE));

    /** Which actions resolve each blocker. Checks with no action here need a feature that doesn't exist yet. */
    private static final Map<Readiness.Code, List<String>> RESOLVED_BY = Map.ofEntries(
            Map.entry(Readiness.Code.POD_MISSING, List.of("upload_pod")),
            Map.entry(Readiness.Code.BILLING_CUSTOMER_MISSING, List.of("set_order_customer")),
            Map.entry(Readiness.Code.BILLING_PROFILE_INCOMPLETE, List.of("update_customer")),
            Map.entry(Readiness.Code.ORDER_TERMS_REVIEW_REQUIRED, List.of("review_order_terms")),
            Map.entry(Readiness.Code.PAYMENT_TERMS_MISSING, List.of("update_customer", "amend_order_terms")),
            Map.entry(Readiness.Code.BILLING_CURRENCY_MISSING, List.of("update_customer", "amend_order_terms")),
            Map.entry(Readiness.Code.TERMS_DIFFER_FROM_PROFILE, List.of("amend_order_terms")),
            Map.entry(Readiness.Code.LINE_HAUL_MISSING, List.of("propose_charge", "approve_charge")),
            Map.entry(Readiness.Code.CHARGES_PENDING, List.of("approve_charge", "reject_charge", "withdraw_charge")),
            Map.entry(Readiness.Code.CURRENCY_MISMATCH, List.of("withdraw_charge", "reject_charge", "void_charge", "propose_charge")),
            Map.entry(Readiness.Code.CHARGE_EVIDENCE_MISSING, List.of("update_charge", "withdraw_charge", "void_charge", "propose_charge")));

    private static final java.util.Set<Readiness.Code> ABOUT_CHARGES = java.util.EnumSet.of(Readiness.Code.CHARGES_PENDING,
            Readiness.Code.CURRENCY_MISMATCH, Readiness.Code.CHARGE_EVIDENCE_MISSING);

    private CheckView actionable(Readiness.Check check) {
        if (check.state() == Readiness.State.MET) {
            return new CheckView(check.code(), check.state(), check.details(), List.of(), List.of(), List.of(), List.of());
        }
        List<String> actions = RESOLVED_BY.getOrDefault(check.code(), List.of());
        List<String> roles = actions.stream().map(ACTIONS::get).flatMap(p -> RolePermissions.matrix().entrySet().stream()
                .filter(e -> e.getValue().contains(p)).map(Map.Entry::getKey)).distinct().sorted().toList();
        List<String> permitted = actions.stream().filter(a -> permissions.allow(ACTIONS.get(a))).toList();
        List<UUID> chargeIds = ABOUT_CHARGES.contains(check.code()) ? check.details().stream().map(UUID::fromString).toList() : List.of();
        return new CheckView(check.code(), check.state(), check.details(), chargeIds, roles, actions, permitted);
    }
}
