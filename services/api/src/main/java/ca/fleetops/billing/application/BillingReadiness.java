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

import ca.fleetops.billing.domain.ChargeEligibility;
import ca.fleetops.billing.domain.CustomerProfile;
import ca.fleetops.billing.domain.Readiness;
import ca.fleetops.dispatch.application.LoadBoard;
import ca.fleetops.dispatch.application.ProblemService;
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
            List<CheckView> checks, List<Amount> amounts, Instant termsCreatedAt) {
    }

    /**
     * One check, made actionable (A3b, #135). {@code chargeIds} are the affected charges (when the check is about
     * charges); {@code responsibleRoles} are the roles whose permissions can resolve it (from the permission matrix);
     * {@code nextActions} are the actions that resolve it, and {@code permittedActions} those the caller may take now.
     */
    public record CheckView(Readiness.Code code, Readiness.State state, List<String> details, List<UUID> chargeIds,
            List<String> responsibleRoles, List<String> nextActions, List<String> permittedActions, List<ChargeActions> charges,
            List<ProblemSummary> problems) {
    }

    /** An open problem a check is about (A4, #142): what it is, how urgent, and who is responsible for it. */
    public record ProblemSummary(UUID problemId, String type, String priority, String billingImpact, UUID responsibleMembershipId,
            String status, List<String> permittedActions) {
    }

    /**
     * What the caller may do now with one affected charge (A3b.1, #140), worked out by the same rules the commands use
     * ({@link ChargeEligibility}). Send {@code version} as the expected version. {@code selfApproval}: approving would
     * be approving one's own charge, so it needs a self-approval reason under the sole-approver exception.
     */
    public record ChargeActions(UUID chargeId, int version, String status, List<String> permittedActions, boolean selfApproval,
            String amount, String currency, Instant proposedAt, Instant changedAt) {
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
    private final ChargeService charges;
    private final ProblemService problems;
    private final WorkOwnershipStore ownership;

    public BillingReadiness(JdbcTemplate jdbc, TransactionTemplate transactions, CurrentPermissions permissions, LoadBoard loads,
            DocumentService documents, CustomerService customers, OrderTermsService terms, ChargeService charges,
            ProblemService problems, WorkOwnershipStore ownership) {
        this.ownership = ownership;
        this.charges = charges;
        this.problems = problems;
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
            ZoneId zone = zone();
            int total = loads.deliveredCount();
            List<LoadBoard.DeliveredLoad> delivered = loads.delivered((int) Math.min((long) page * size, Integer.MAX_VALUE), size);
            java.util.Map<String, BigDecimal[]> pageTotals = new java.util.TreeMap<>();
            List<Item> items = evaluate(delivered, zone, pageTotals, ownership.viewer());
            List<Amount> amounts = pageTotals.entrySet().stream()
                    .map(e -> new Amount(e.getKey(), e.getValue()[0].toPlainString(), e.getValue()[1].toPlainString())).toList();
            return new Page(page, size, total, items, amounts);
        });
    }

    /** The organization's time zone, for times shown as text. */
    ZoneId zone() {
        return ZoneId.of(jdbc.queryForObject("SELECT time_zone FROM fleetops.organization WHERE id = fleetops.current_org_id()",
                String.class));
    }

    /**
     * Readiness for every delivered load of the selected organization (G-1, #155), for other services inside their own
     * transaction; they check their own permission. Loads are read in batches of {@link #MAX_SIZE}, each with a fixed
     * number of queries (never one query per load).
     */
    public List<Item> allDelivered(Viewer viewer) {
        ZoneId zone = zone();
        List<Item> all = new java.util.ArrayList<>();
        for (int offset = 0;; offset += MAX_SIZE) {
            List<LoadBoard.DeliveredLoad> batch = loads.delivered(offset, MAX_SIZE);
            if (!batch.isEmpty()) {
                all.addAll(evaluate(batch, zone, new java.util.TreeMap<>(), viewer));
            }
            if (batch.size() < MAX_SIZE) {
                return all;
            }
        }
    }

    /** Readiness for one load, if it is delivered (inside the caller's transaction; #153). */
    public java.util.Optional<Item> forLoad(UUID loadId, Viewer viewer) {
        return factsForLoad(loadId).map(f -> evaluate(f, viewer));
    }

    /**
     * Everything readiness reads from the database for some delivered loads (G-5 performance, #94). It doesn't depend
     * on who is asking, so one read serves any number of people: {@link #evaluate(Facts, Viewer)} then works out each
     * person's actions without touching the database.
     */
    public record Facts(List<LoadBoard.DeliveredLoad> delivered, ZoneId zone, Instant now, Map<UUID, Integer> pods,
            Map<UUID, CustomerService.CustomerView> payers, Map<UUID, OrderTermsService.Facts> orderTerms,
            Map<UUID, List<DocumentService.Stored>> stored, Map<UUID, List<OpenCharge>> openCharges,
            Map<UUID, List<ProblemService.OpenProblem>> openProblems, ChargeEligibility.Policy policy) {
    }

    /** The facts of one load, if it is delivered (inside the caller's transaction). A fixed number of queries. */
    public java.util.Optional<Facts> factsForLoad(UUID loadId) {
        return loads.deliveredLoad(loadId).map(d -> facts(List.of(d), zone()));
    }

    /** Readiness of the one load in {@code facts}, with actions worked out for {@code viewer}. No database work. */
    public Item evaluate(Facts facts, Viewer viewer) {
        return evaluate(facts, new java.util.TreeMap<>(), viewer).getFirst();
    }

    private Facts facts(List<LoadBoard.DeliveredLoad> delivered, ZoneId zone) {
        Map<UUID, Integer> pods = documents.latestPodVersions(delivered.stream().map(LoadBoard.DeliveredLoad::loadId).toList());
        List<UUID> orders = delivered.stream().map(LoadBoard.DeliveredLoad::orderId).distinct().toList();
        Map<UUID, CustomerService.CustomerView> payers = customers.customersOfOrders(orders);
        Map<UUID, OrderTermsService.Facts> orderTerms = terms.factsOfOrders(orders);
        List<UUID> loadIds = delivered.stream().map(LoadBoard.DeliveredLoad::loadId).toList();
        Map<UUID, List<DocumentService.Stored>> stored = documents.storedDocuments(loadIds);
        Map<UUID, List<OpenCharge>> openCharges = openCharges(loadIds, stored);
        Map<UUID, List<ProblemService.OpenProblem>> openProblems = problems.openProblems(loadIds);
        ChargeEligibility.Policy policy = openCharges.isEmpty() ? new ChargeEligibility.Policy(false, null, 0) : charges.eligibilityPolicy(false);
        return new Facts(delivered, zone, Instant.now(), pods, payers, orderTerms, stored, openCharges, openProblems, policy);
    }

    /** Readiness for one batch of delivered loads; adds their open charges to {@code totals} per currency. */
    private List<Item> evaluate(List<LoadBoard.DeliveredLoad> delivered, ZoneId zone, java.util.Map<String, BigDecimal[]> pageTotals,
            Viewer viewer) {
        return evaluate(facts(delivered, zone), pageTotals, viewer);
    }

    /** The same, from facts already read: no database work, so it can run once per person. */
    private List<Item> evaluate(Facts facts, java.util.Map<String, BigDecimal[]> pageTotals, Viewer viewer) {
        List<LoadBoard.DeliveredLoad> delivered = facts.delivered();
        ZoneId zone = facts.zone();
        Map<UUID, Integer> pods = facts.pods();
        Map<UUID, CustomerService.CustomerView> payers = facts.payers();
        Map<UUID, OrderTermsService.Facts> orderTerms = facts.orderTerms();
        Map<UUID, List<DocumentService.Stored>> stored = facts.stored();
        Map<UUID, List<OpenCharge>> openCharges = facts.openCharges();
        Map<UUID, List<ProblemService.OpenProblem>> openProblems = facts.openProblems();
        // Actions are worked out for the viewer (the signed-in member, or a person someone wants to assign work to).
        Caller caller = new Caller(new ChargeEligibility.Actor(viewer.member(), viewer.allow(Permission.CHARGES_PROPOSE),
                viewer.allow(Permission.CHARGES_APPROVE)), facts.policy(), viewer);
        Instant now = facts.now();
        return delivered.stream().map(d -> {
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
                    chargeFacts(loadCharges, currency), problemFacts(openProblems.getOrDefault(d.loadId(), List.of())),
                    documentFacts(stored.getOrDefault(d.loadId(), List.of())));
            List<ProblemService.OpenProblem> loadProblems = openProblems.getOrDefault(d.loadId(), List.of());
            List<Amount> amounts = totals(loadCharges);
            for (OpenCharge oc : loadCharges) {
                BigDecimal[] sum = pageTotals.computeIfAbsent(oc.currency(), k -> zeros());
                sum[oc.status().equals("approved") ? 0 : 1] = sum[oc.status().equals("approved") ? 0 : 1].add(oc.amount());
            }
            long waiting = Math.max(0, Duration.between(d.deliveredAt(), now).toHours());
            return new Item(d.loadId(), d.orderReference(), d.deliveredAt(), ShownTime.at(d.deliveredAt(), zone), waiting, pod,
                    c == null ? null : c.customerId(), c == null ? null : c.legalName(), t == null ? null : t.billingCurrency(),
                    t == null ? null : t.version(), result.ready(), result.checks().stream()
                    .map(check -> actionable(check, loadCharges, loadProblems, caller, t == null ? null
                            : new ChargeEligibility.Terms(t.version(), t.billingCurrency()))).toList(), amounts,
                    t == null ? null : t.createdAt());
        }).toList();
    }

    // ---- A3b: charges (#135) -------------------------------------------------------------------------

    private static Instant instant(java.sql.Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    /** A4.2: the latest stored version of each document type of one load. */
    static Readiness.DocumentFacts documentFacts(List<DocumentService.Stored> stored) {
        Map<String, Integer> latest = new java.util.HashMap<>();
        stored.forEach(d -> latest.merge(d.documentType(), d.version(), Math::max));
        return new Readiness.DocumentFacts(latest);
    }

    /** The signed-in member and the sole-approver policy, read once per page. */
    private record Caller(ChargeEligibility.Actor actor, ChargeEligibility.Policy policy, Viewer viewer) {
    }

    /**
     * A proposed or approved charge of a delivered load. Rejected, withdrawn and voided are never read here.
     * {@code hasEvidence}: the charge points to a stored document of the same load whose type fits the charge (A3b.1).
     */
    record OpenCharge(UUID loadId, UUID chargeId, String type, BigDecimal amount, String currency, String status, boolean hasEvidence,
            int version, UUID proposer, UUID editor, int termsVersion, Instant proposedAt, Instant changedAt) {

        ChargeEligibility.Charge facts() {
            return new ChargeEligibility.Charge(status, proposer, editor, termsVersion, currency);
        }
    }

    /**
     * A non-null evidence ID is not enough (A3b.1): the document must be one the documents module has stored for this
     * same load (so this organization; only files that passed the virus scan get a row), and of a type that fits the
     * charge. A POD never satisfies a lumper receipt.
     */
    public static boolean evidenceVerified(String chargeType, UUID evidenceId, List<DocumentService.Stored> loadDocuments) {
        if (evidenceId == null) {
            return false;
        }
        return loadDocuments.stream().anyMatch(d -> d.documentId().equals(evidenceId)
                && ChargeEligibility.evidenceFits(chargeType, d.documentType()));
    }

    private Map<UUID, List<OpenCharge>> openCharges(List<UUID> loadIds, Map<UUID, List<DocumentService.Stored>> stored) {
        Map<UUID, List<OpenCharge>> found = new java.util.HashMap<>();
        if (loadIds.isEmpty()) {
            return found;
        }
        String ids = "{" + String.join(",", loadIds.stream().map(UUID::toString).toList()) + "}";
        jdbc.query("""
                SELECT load_id, id, charge_type, amount, currency, status, evidence_id, version, proposed_by, changed_by, terms_version,
                       (SELECT e.changed_at FROM fleetops.charge_event e
                         WHERE e.organization_id = c.organization_id AND e.charge_id = c.id AND e.version = 1) AS proposed_at,
                       changed_at
                FROM fleetops.charge c WHERE c.load_id = ANY (?::uuid[]) AND c.status IN ('proposed', 'approved') ORDER BY c.load_id, c.id
                """, (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                    UUID load = rs.getObject(1, UUID.class);
                    found.computeIfAbsent(load, k -> new java.util.ArrayList<>()).add(new OpenCharge(load, rs.getObject(2, UUID.class),
                            rs.getString(3), rs.getBigDecimal(4), rs.getString(5), rs.getString(6),
                            evidenceVerified(rs.getString(3), rs.getObject(7, UUID.class), stored.getOrDefault(load, List.of())),
                            rs.getInt(8), rs.getObject(9, UUID.class), rs.getObject(10, UUID.class), rs.getInt(11),
                            instant(rs.getTimestamp(12)), instant(rs.getTimestamp(13))));
                }, ids);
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
        List<String> evidence = charges.stream().filter(c -> ChargeEligibility.REQUIRED_EVIDENCE.containsKey(c.type()) && !c.hasEvidence())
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
            Map.entry("upload_document", Permission.LOADS_DISPATCH),
            Map.entry("upload_receipt", Permission.DOCUMENTS_UPLOAD_RECEIPTS),
            Map.entry("set_order_customer", Permission.ORDERS_CUSTOMER),
            Map.entry("update_customer", Permission.CUSTOMERS_MANAGE),
            Map.entry("review_order_terms", Permission.ORDERS_TERMS),
            Map.entry("amend_order_terms", Permission.ORDERS_TERMS),
            Map.entry("propose_charge", Permission.CHARGES_PROPOSE),
            Map.entry("update_charge", Permission.CHARGES_PROPOSE),
            Map.entry("withdraw_charge", Permission.CHARGES_PROPOSE),
            Map.entry("approve_charge", Permission.CHARGES_APPROVE),
            Map.entry("reject_charge", Permission.CHARGES_APPROVE),
            Map.entry("void_charge", Permission.CHARGES_APPROVE),
            Map.entry("resolve_problem", Permission.PROBLEMS_MANAGE),
            Map.entry("cancel_problem", Permission.PROBLEMS_MANAGE),
            Map.entry("release_hold", Permission.BILLING_HOLD_RELEASE));

    /** Which actions resolve each blocker. Checks with no action here need a feature that doesn't exist yet. */
    private static final Map<Readiness.Code, List<String>> RESOLVED_BY = Map.ofEntries(
            Map.entry(Readiness.Code.POD_MISSING, List.of("upload_pod")),
            Map.entry(Readiness.Code.REQUIRED_DOCUMENT_MISSING, List.of("upload_document", "upload_receipt")),
            Map.entry(Readiness.Code.BILLING_CUSTOMER_MISSING, List.of("set_order_customer")),
            Map.entry(Readiness.Code.BILLING_PROFILE_INCOMPLETE, List.of("update_customer")),
            Map.entry(Readiness.Code.ORDER_TERMS_REVIEW_REQUIRED, List.of("review_order_terms")),
            Map.entry(Readiness.Code.PAYMENT_TERMS_MISSING, List.of("update_customer", "amend_order_terms")),
            Map.entry(Readiness.Code.BILLING_CURRENCY_MISSING, List.of("update_customer", "amend_order_terms")),
            Map.entry(Readiness.Code.TERMS_DIFFER_FROM_PROFILE, List.of("amend_order_terms")),
            Map.entry(Readiness.Code.LINE_HAUL_MISSING, List.of("propose_charge", "approve_charge")),
            Map.entry(Readiness.Code.CHARGES_PENDING, List.of("approve_charge", "reject_charge", "withdraw_charge")),
            Map.entry(Readiness.Code.CURRENCY_MISMATCH, List.of("withdraw_charge", "reject_charge", "void_charge", "propose_charge")),
            Map.entry(Readiness.Code.CHARGE_EVIDENCE_MISSING, List.of("update_charge", "withdraw_charge", "void_charge", "propose_charge")),
            Map.entry(Readiness.Code.BILLING_HOLD, List.of("resolve_problem", "cancel_problem", "release_hold")),
            Map.entry(Readiness.Code.PROBLEMS_OPEN, List.of("resolve_problem")));

    private static final java.util.Set<String> ON_A_PROBLEM = java.util.Set.of("resolve_problem", "cancel_problem", "release_hold");

    private static final java.util.Set<Readiness.Code> ABOUT_PROBLEMS = java.util.EnumSet.of(Readiness.Code.BILLING_HOLD,
            Readiness.Code.PROBLEMS_OPEN);

    /**
     * A load's problems for readiness: every hold blocks, whether or not the problem is still open (A4.1: only a
     * financial release ends a hold); open problems without a hold only inform.
     */
    static Readiness.ProblemFacts problemFacts(List<ProblemService.OpenProblem> problems) {
        return new Readiness.ProblemFacts(
                problems.stream().filter(p -> p.billingImpact().equals("hold")).map(p -> p.problemId().toString()).toList(),
                problems.stream().filter(p -> !p.billingImpact().equals("hold") && p.status().equals("open"))
                        .map(p -> p.problemId().toString()).toList());
    }

    private static final java.util.Set<Readiness.Code> ABOUT_CHARGES = java.util.EnumSet.of(Readiness.Code.CHARGES_PENDING,
            Readiness.Code.CURRENCY_MISMATCH, Readiness.Code.CHARGE_EVIDENCE_MISSING);

    /** Actions taken on one existing charge; the rest (propose, upload, customer, terms) are taken on the load or order. */
    private static final Map<String, ChargeEligibility.Action> ON_A_CHARGE = java.util.Arrays.stream(ChargeEligibility.Action.values())
            .collect(java.util.stream.Collectors.toMap(a -> a.code, a -> a));

    private CheckView actionable(Readiness.Check check, List<OpenCharge> loadCharges, List<ProblemService.OpenProblem> loadProblems,
            Caller caller, ChargeEligibility.Terms terms) {
        UUID member = caller == null ? null : caller.actor().member();
        if (check.state() == Readiness.State.MET) {
            return new CheckView(check.code(), check.state(), check.details(), List.of(), List.of(), List.of(), List.of(), List.of(),
                    List.of());
        }
        List<ProblemSummary> problemsHere = ABOUT_PROBLEMS.contains(check.code()) ? loadProblems.stream()
                .filter(p -> check.details().contains(p.problemId().toString()))
                .map(p -> new ProblemSummary(p.problemId(), p.type(), p.priority(), p.billingImpact(), p.responsibleMembershipId(),
                        p.status(), member == null ? List.of() : ProblemService.permittedActions(p, member,
                                caller.viewer().allow(Permission.PROBLEMS_MANAGE), caller.viewer().allow(Permission.BILLING_HOLD_RELEASE))))
                        .toList()
                : List.of();
        java.util.Set<String> onSomeProblem = new java.util.HashSet<>();
        problemsHere.forEach(p -> onSomeProblem.addAll(p.permittedActions()));
        List<String> actions = RESOLVED_BY.getOrDefault(check.code(), List.of());
        if (check.code() == Readiness.Code.REQUIRED_DOCUMENT_MISSING && !DocumentService.RECEIPT_TYPES.contains(check.details().getFirst())) {
            // Only receipts can come through the receipts upload; the rest are dispatch documents.
            actions = List.of("upload_document");
        }
        List<String> roles = actions.stream().map(ACTIONS::get).flatMap(p -> RolePermissions.matrix().entrySet().stream()
                .filter(e -> e.getValue().contains(p)).map(Map.Entry::getKey)).distinct().sorted().toList();
        // The charges this check is about: those it names, or, for a missing line haul, the proposed line hauls.
        List<UUID> chargeIds = ABOUT_CHARGES.contains(check.code()) ? check.details().stream().map(UUID::fromString).toList()
                : check.code() == Readiness.Code.LINE_HAUL_MISSING ? loadCharges.stream()
                        .filter(c -> c.type().equals("line_haul") && c.status().equals("proposed")).map(OpenCharge::chargeId).toList()
                : List.of();
        List<ChargeActions> perCharge = new java.util.ArrayList<>();
        java.util.Set<String> onSomeCharge = new java.util.HashSet<>();
        for (UUID id : chargeIds) {
            OpenCharge c = loadCharges.stream().filter(o -> o.chargeId().equals(id)).findFirst().orElse(null);
            if (c == null || caller == null) {
                continue;
            }
            List<String> allowed = actions.stream().filter(ON_A_CHARGE::containsKey)
                    .filter(a -> ChargeEligibility.refusal(ON_A_CHARGE.get(a), c.facts(), caller.actor(), caller.policy(), terms, true) == null)
                    .toList();
            onSomeCharge.addAll(allowed);
            perCharge.add(new ChargeActions(id, c.version(), c.status(), allowed,
                    allowed.contains("approve_charge") && ChargeEligibility.needsSelfApproval(c.facts(), caller.actor()),
                    c.amount().toPlainString(), c.currency(), c.proposedAt(), c.changedAt()));
        }
        // Load-level actions by role; charge actions only when allowed on at least one affected charge.
        // Charge and problem actions only when allowed on at least one affected record; others by role.
        List<String> permitted = actions.stream().filter(a -> ON_A_CHARGE.containsKey(a) ? onSomeCharge.contains(a)
                : ON_A_PROBLEM.contains(a) && !problemsHere.isEmpty() ? onSomeProblem.contains(a)
                : caller.viewer().allow(ACTIONS.get(a))).toList();
        return new CheckView(check.code(), check.state(), check.details(), chargeIds, roles, actions, permitted, List.copyOf(perCharge),
                problemsHere);
    }
}
