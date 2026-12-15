package ca.fleetops.billing.application;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.billing.domain.Readiness;
import ca.fleetops.dispatch.application.LoadBoard;
import ca.fleetops.dispatch.application.ProblemService;
import ca.fleetops.platform.authorization.CurrentPermissions;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.platform.authorization.RolePermissions;
import ca.fleetops.platform.tenancy.application.TenantContext;

/**
 * One prioritized list of what needs doing across the organization's loads (G-1, #155; workspace plan, #149). It is
 * a read model over the same sources as billing readiness and problems, so it never disagrees with them:
 * <ul>
 *   <li>every open problem, on any load, and every closed problem that still holds billing (one item each);</li>
 *   <li>every readiness blocker of a delivered load, except the problem checks (already listed as problems), so no
 *       blocker appears twice. Unknown checks (tax, A-14) apply to every load and nobody can act on them yet, so they
 *       are not listed.</li>
 * </ul>
 * Callers need {@code loads.view}. Without {@code billing.read} they see only problems and document blockers, and no
 * amounts. Amounts are never added across currencies (CR-17).
 * <p>Blocked revenue (#159): the open charges of the delivered loads that have at least one <em>financial</em> blocker
 * in the filtered list (a readiness blocker or a billing hold; an open problem without a hold never counts), each load
 * once per currency, approved and pending apart.
 * <p>Age (#159): {@code deliveredAt} and {@code blockerSince} are kept apart. {@code blockerSince} is taken only from a
 * source record ({@code blockerSinceSource}: problem_opened, hold_set, charge_proposed, charge_saved,
 * charge_or_terms_saved); when no record says when a blocker began it is null, and {@code ageHours} is measured from
 * delivery ({@code ageBasis = delivery}). Nothing is invented.
 * <p>Currency filter (#159): it selects <em>loads</em> whose order currency or open charges are in that currency, and
 * keeps all their items (documents and problems too); amounts and totals then show only that currency. Problems on
 * loads that aren't delivered yet have no currency facts here, so a currency filter leaves them out.
 * <p>Priorities are defaults pending carrier validation (UX-01); nothing about tax is assumed.
 */
@Service
public class ActionRequired {

    public static final int DEFAULT_SIZE = 50;
    public static final int MAX_SIZE = 200;

    /** What kind of work an item is; a filter. */
    public enum Kind {
        PROBLEM, DOCUMENT, CHARGE, CUSTOMER
    }

    /** Sort orders. {@code PRIORITY}: priority, then oldest first. {@code AGE}: oldest first. {@code LOAD}: load reference. */
    public enum Sort {
        PRIORITY, AGE, LOAD
    }

    /**
     * Work views (#153). {@code MINE}: the responsible person is me. {@code TEAM}: my roles can resolve it.
     * {@code UNASSIGNED}: no responsible person (roles only). {@code WAITING}: someone else is responsible.
     */
    public enum View {
        ALL, MINE, TEAM, UNASSIGNED, WAITING
    }

    /** Filters; null means "any". {@code actionable}: only items the caller can act on now. */
    /**
     * {@code query} (G-6): text the caller typed, already checked (2 to 100 characters). Every word must appear, ignoring
     * case and accents, in the load reference, the blocker code, or the customer name when the caller may see customers.
     * It never matches free text (problem summaries, reasons), amounts or anything the caller can't see.
     */
    public record Filter(Set<String> codes, Kind kind, String priority, UUID loadId, Boolean actionable, String currency, View view,
            String query) {

        public Filter(Set<String> codes, Kind kind, String priority, UUID loadId, Boolean actionable, String currency) {
            this(codes, kind, priority, loadId, actionable, currency, null, null);
        }

        public Filter(Set<String> codes, Kind kind, String priority, UUID loadId, Boolean actionable, String currency, View view) {
            this(codes, kind, priority, loadId, actionable, currency, view, null);
        }
    }

    /**
     * One thing to do. {@code id} is stable while the blocker exists and when it comes back: {@code CODE:load} or
     * {@code REQUIRED_DOCUMENT_MISSING:load:type} for readiness blockers, {@code PROBLEM:problem} for problems (the
     * same whether or not the problem holds billing). {@code amounts} are the affected charges only, per currency, and
     * only for callers with billing access (otherwise null); never add them up across items, use the page's
     * {@code blocked} totals.
     * <p>Responsibility (#153), in this order: the item's assignment ({@code assignedMembershipId}; for a problem
     * without one, the problem's responsible person), else the load's default owner ({@code loadOwnerMembershipId}),
     * else the roles. {@code responsibleMembershipId} and {@code responsibleBasis} (assignment, problem_responsible,
     * load_owner, roles) say which applied. Only active members whose current role can still resolve the item count:
     * a named person who is no longer active is skipped with {@code namedPersonInactive}; one whose role no longer
     * resolves it (permissions changed) is skipped with {@code namedPersonCannotAct}. {@code assignmentVersion} (0 when
     * never assigned) is the expected version for assign, claim and give-back.
     * <p>{@code customerName} (G-6): the order's billing customer, only for callers with {@code customers.view}; else null.
     */
    public record Item(String id, Kind kind, String code, String explanation, String priority, Instant deliveredAt, Instant blockerSince,
            String blockerSinceSource, String ageBasis, long ageHours, UUID loadId, String loadReference, List<String> responsibleRoles,
            UUID assignedMembershipId, List<String> permittedActions, List<BillingReadiness.Amount> amounts, References references,
            UUID loadOwnerMembershipId, UUID responsibleMembershipId, String responsibleBasis, boolean namedPersonInactive,
            boolean namedPersonCannotAct, int assignmentVersion, String customerName) {

        Item withOwnership(UUID assigned, UUID loadOwner, UUID responsible, String basis, boolean inactive, boolean cannotAct, int version) {
            return new Item(id, kind, code, explanation, priority, deliveredAt, blockerSince, blockerSinceSource, ageBasis, ageHours, loadId,
                    loadReference, responsibleRoles, assigned, permittedActions, amounts, references, loadOwner, responsible, basis, inactive,
                    cannotAct, version, customerName);
        }

        /** G-6: the billing customer's name, only for callers who may see customers ({@code customers.view}); else null. */
        Item withCustomer(String name) {
            return new Item(id, kind, code, explanation, priority, deliveredAt, blockerSince, blockerSinceSource, ageBasis, ageHours, loadId,
                    loadReference, responsibleRoles, assignedMembershipId, permittedActions, amounts, references, loadOwnerMembershipId,
                    responsibleMembershipId, responsibleBasis, namedPersonInactive, namedPersonCannotAct, assignmentVersion, name);
        }

        Item withAmounts(List<BillingReadiness.Amount> only) {
            return new Item(id, kind, code, explanation, priority, deliveredAt, blockerSince, blockerSinceSource, ageBasis, ageHours, loadId,
                    loadReference, responsibleRoles, assignedMembershipId, permittedActions, only, references, loadOwnerMembershipId,
                    responsibleMembershipId, responsibleBasis, namedPersonInactive, namedPersonCannotAct, assignmentVersion, customerName);
        }

        /** The instant the age is measured from: when the blocker began if known, else delivery. */
        Instant ageFrom() {
            return blockerSince != null ? blockerSince : deliveredAt;
        }

        boolean financial() {
            return kind != Kind.PROBLEM || "BILLING_HOLD".equals(code);
        }
    }

    /** The records behind an item. */
    public record References(UUID problemId, String problemStatus, String documentType, List<UUID> chargeIds, UUID customerId) {
    }

    /**
     * A page. {@code total} counts the filtered items. {@code blocked} is the open charges (approved and pending) of the
     * distinct loads in the filtered list, per currency, each load counted once; null without billing access.
     * {@code counts} is the number of filtered items per code.
     */
    public record Page(int page, int size, int total, List<Item> items, List<BillingReadiness.Amount> blocked, Map<String, Integer> counts,
            boolean financialDetails, Map<String, Integer> views) {
    }

    /** Default priority of each readiness blocker (pending carrier validation). Problems use their own priority. */
    private static final Map<Readiness.Code, String> PRIORITY = Map.ofEntries(
            Map.entry(Readiness.Code.POD_MISSING, "high"),
            Map.entry(Readiness.Code.REQUIRED_DOCUMENT_MISSING, "high"),
            Map.entry(Readiness.Code.CHARGE_EVIDENCE_MISSING, "high"),
            Map.entry(Readiness.Code.CURRENCY_MISMATCH, "high"),
            Map.entry(Readiness.Code.ORDER_TERMS_REVIEW_REQUIRED, "high"),
            Map.entry(Readiness.Code.BILLING_CUSTOMER_MISSING, "high"),
            Map.entry(Readiness.Code.LINE_HAUL_MISSING, "normal"),
            Map.entry(Readiness.Code.CHARGES_PENDING, "normal"),
            Map.entry(Readiness.Code.BILLING_PROFILE_INCOMPLETE, "normal"),
            Map.entry(Readiness.Code.PAYMENT_TERMS_MISSING, "normal"),
            Map.entry(Readiness.Code.BILLING_CURRENCY_MISSING, "normal"));

    private static final Map<String, Integer> RANK = Map.of("critical", 0, "high", 1, "normal", 2);

    private static final Map<String, String> EXPLANATION = Map.ofEntries(
            Map.entry("BILLING_HOLD", "A problem holds billing for this load until an owner or manager releases it."),
            Map.entry("PROBLEM_OPEN", "An operational problem on this load is still open."),
            Map.entry("POD_MISSING", "The load is delivered but no proof of delivery is stored."),
            Map.entry("REQUIRED_DOCUMENT_MISSING", "The customer's terms require a document that isn't stored for this load."),
            Map.entry("CHARGE_EVIDENCE_MISSING", "A charge needs a stored receipt of the right type."),
            Map.entry("CURRENCY_MISMATCH", "A charge is in a different currency from the order's terms."),
            Map.entry("ORDER_TERMS_REVIEW_REQUIRED", "This order has no commercial terms yet; someone must review them."),
            Map.entry("BILLING_CUSTOMER_MISSING", "The order has no billing customer."),
            Map.entry("LINE_HAUL_MISSING", "No approved line haul charge yet."),
            Map.entry("CHARGES_PENDING", "Charges are waiting for approval."),
            Map.entry("BILLING_PROFILE_INCOMPLETE", "The billing customer's contact details are incomplete."),
            Map.entry("PAYMENT_TERMS_MISSING", "The order's terms have no payment terms."),
            Map.entry("BILLING_CURRENCY_MISSING", "The order's terms have no billing currency."));

    /** Readiness blockers a caller without billing access may still see (documents dispatch handles). */
    private static final Set<Readiness.Code> OPERATIONAL = Set.of(Readiness.Code.POD_MISSING, Readiness.Code.REQUIRED_DOCUMENT_MISSING);

    /** Listed as problem items instead, so they are not counted twice. */
    private static final Set<Readiness.Code> SHOWN_AS_PROBLEMS = Set.of(Readiness.Code.BILLING_HOLD, Readiness.Code.PROBLEMS_OPEN,
            Readiness.Code.NO_BILLING_HOLDS);

    private static final List<String> PROBLEM_ROLES = roles(Permission.PROBLEMS_MANAGE);
    private static final List<String> RELEASE_ROLES = roles(Permission.BILLING_HOLD_RELEASE);

    private final TransactionTemplate transactions;
    private final CurrentPermissions permissions;
    private final BillingReadiness readiness;
    private final ProblemService problems;
    private final LoadBoard loads;
    private final WorkOwnershipStore ownership;
    private final CustomerService customers;

    public ActionRequired(TransactionTemplate transactions, CurrentPermissions permissions, BillingReadiness readiness,
            ProblemService problems, LoadBoard loads, WorkOwnershipStore ownership, CustomerService customers) {
        this.ownership = ownership;
        this.customers = customers;
        this.transactions = transactions;
        this.permissions = permissions;
        this.readiness = readiness;
        this.problems = problems;
        this.loads = loads;
    }

    public Page page(int page, int size, Filter filter, Sort sort) {
        if (page < 0 || size < 1 || size > MAX_SIZE) {
            throw new BillingProblem(BillingProblem.Kind.INVALID_PAGE);
        }
        return transactions.execute(status -> {
            if (TenantContext.current().organization().isEmpty()) {
                throw new BillingProblem(BillingProblem.Kind.ORGANIZATION_REQUIRED);
            }
            if (!permissions.allow(Permission.LOADS_VIEW)) {
                throw new BillingProblem(BillingProblem.Kind.NOT_ALLOWED);
            }
            Viewer viewer = ownership.viewer();
            boolean financial = viewer.allow(Permission.BILLING_READ);
            Built built = build(readiness.allDelivered(viewer), problems.allOpenProblems(), viewer);
            WorkOwnershipStore.Me me = new WorkOwnershipStore.Me(viewer.member(), viewer.roles());
            String currency = filter == null ? null : filter.currency();
            List<Item> others = built.items().stream().filter(i -> matches(i, filter, built.loadCurrencies()))
                    .map(i -> currency == null || i.amounts() == null ? i
                            : i.withAmounts(i.amounts().stream().filter(a -> a.currency().equals(currency)).toList()))
                    .toList();
            Map<String, Integer> views = new LinkedHashMap<>();
            for (View v : View.values()) {
                views.put(v.name().toLowerCase(java.util.Locale.ROOT), (int) others.stream().filter(i -> inView(i, v, me)).count());
            }
            View view = filter == null || filter.view() == null ? View.ALL : filter.view();
            List<Item> filtered = others.stream().filter(i -> inView(i, view, me)).sorted(order(sort)).toList();
            int from = (int) Math.min((long) page * size, filtered.size());
            int to = Math.min(from + size, filtered.size());
            Map<String, Integer> counts = new TreeMap<>();
            filtered.forEach(i -> counts.merge(i.code(), 1, Integer::sum));
            return new Page(page, size, filtered.size(), filtered.subList(from, to),
                    financial ? blocked(filtered, built.loadAmounts(), currency) : null, counts, financial, views);
        });
    }

    /** Everything the list is built from, before filters and views. */
    private record Built(List<Item> items, Map<UUID, List<BillingReadiness.Amount>> loadAmounts, Map<UUID, Set<String>> loadCurrencies) {
    }

    /**
     * #153: the items of one load, with ownership, for the ownership commands (inside the caller's transaction; the
     * caller checks its own permission). Uses the same rules as the list, so an item can be claimed or assigned only if
     * the list would show it.
     */
    public List<Item> itemsOfLoad(UUID load, Viewer viewer) {
        LoadFacts facts = factsOfLoad(load);
        Built built = raw(facts.readiness().map(f -> List.of(readiness.evaluate(f, viewer))).orElse(List.of()), facts.problems(), viewer,
                facts.references());
        return new Built(withCustomers(withOwnership(built.items()), viewer), built.loadAmounts(), built.loadCurrencies()).items();
    }

    /**
     * What the items of one load are built from (G-5 performance, #94): readiness facts if delivered, open problems,
     * and the load's reference. Nothing here depends on who is asking.
     */
    public record LoadFacts(UUID load, java.util.Optional<BillingReadiness.Facts> readiness, List<ProblemService.OpenProblem> problems,
            Map<UUID, String> references) {
    }

    /** The facts of one load, read once (a fixed number of queries, inside the caller's transaction). */
    public LoadFacts factsOfLoad(UUID load) {
        List<ProblemService.OpenProblem> open = problems.openProblems(List.of(load)).getOrDefault(load, List.of());
        return new LoadFacts(load, readiness.factsForLoad(load), open,
                open.isEmpty() ? Map.of() : loads.orderReferences(List.of(load)));
    }

    /**
     * The items of one load as {@code viewer} would see them, with their permittedActions, from facts already read:
     * the same rules as the list, without ownership or customer names, and without any database work. Used to judge
     * many people against one load (who can take an item).
     */
    public List<Item> actionsOfLoad(LoadFacts facts, Viewer viewer) {
        return raw(facts.readiness().map(f -> List.of(readiness.evaluate(f, viewer))).orElse(List.of()), facts.problems(), viewer,
                facts.references()).items();
    }

    /** Item codes anyone with {@code loads.view} may see; every other code needs {@code billing.read}. */
    private static final Set<String> OPERATIONAL_CODES = Set.of("PROBLEM", "BILLING_HOLD", "PROBLEM_OPEN", "POD_MISSING",
            "REQUIRED_DOCUMENT_MISSING");

    /**
     * Whether this person may see an item at all, from its ID alone (#153 review): the same rule the list uses, so
     * assignment history and give-back of an item that is no longer on the list follow it too.
     */
    public static boolean visible(String itemId, Viewer viewer) {
        int colon = itemId == null ? -1 : itemId.indexOf(':');
        if (colon < 0 || !viewer.allow(Permission.LOADS_VIEW)) {
            return false;
        }
        return OPERATIONAL_CODES.contains(itemId.substring(0, colon)) || viewer.allow(Permission.BILLING_READ);
    }

    private Built build(List<BillingReadiness.Item> delivered, List<ProblemService.OpenProblem> open, Viewer viewer) {
        Built built = raw(delivered, open, viewer, loads.orderReferences(open.stream().map(ProblemService.OpenProblem::loadId).distinct().toList()));
        return new Built(withCustomers(withOwnership(built.items()), viewer), built.loadAmounts(), built.loadCurrencies());
    }

    /** The items before ownership and customer names: only computation, given the problems' load references. */
    private Built raw(List<BillingReadiness.Item> delivered, List<ProblemService.OpenProblem> open, Viewer viewer,
            Map<UUID, String> references) {
        boolean financial = viewer.allow(Permission.BILLING_READ);
        Instant now = Instant.now();
        List<Item> all = new ArrayList<>();
        Map<UUID, List<BillingReadiness.Amount>> loadAmounts = new HashMap<>();
        Map<UUID, Set<String>> loadCurrencies = new HashMap<>();
        Map<UUID, Instant> deliveredAt = new HashMap<>();

        // Readiness blockers of delivered loads (problem checks excluded: listed as problems below).
        for (BillingReadiness.Item load : delivered) {
            loadAmounts.put(load.loadId(), load.amounts());
            deliveredAt.put(load.loadId(), load.deliveredAt());
            Set<String> currencies = new HashSet<>();
            if (load.billingCurrency() != null) {
                currencies.add(load.billingCurrency());
            }
            load.amounts().forEach(a -> currencies.add(a.currency()));
            loadCurrencies.put(load.loadId(), currencies);
            for (BillingReadiness.CheckView check : load.checks()) {
                if (check.state() != Readiness.State.BLOCKER || SHOWN_AS_PROBLEMS.contains(check.code())) {
                    continue;
                }
                if (!financial && !OPERATIONAL.contains(check.code())) {
                    continue;
                }
                String document = check.code() == Readiness.Code.REQUIRED_DOCUMENT_MISSING ? check.details().getFirst() : null;
                String id = check.code() + ":" + load.loadId() + (document == null ? "" : ":" + document);
                Since since = since(check, load);
                all.add(item(id, kind(check.code()), check.code().name(), explanation(check.code(), document),
                        PRIORITY.getOrDefault(check.code(), "normal"), load.deliveredAt(), since, now, load.loadId(), load.orderReference(),
                        check.responsibleRoles(), null, check.permittedActions(), financial ? chargeAmounts(check) : null,
                        new References(null, null, document, check.chargeIds(), load.customerId())));
            }
        }

        // Problems, on any load (one item each).
        UUID member = viewer.member();
        boolean mayManage = viewer.allow(Permission.PROBLEMS_MANAGE);
        boolean mayRelease = viewer.allow(Permission.BILLING_HOLD_RELEASE);
        for (ProblemService.OpenProblem p : open) {
            boolean hold = p.billingImpact().equals("hold");
            String code = hold ? "BILLING_HOLD" : "PROBLEM_OPEN";
            List<String> roles = hold && !p.status().equals("open") ? RELEASE_ROLES : hold ? union(PROBLEM_ROLES, RELEASE_ROLES) : PROBLEM_ROLES;
            Since since = hold ? new Since(p.holdSetAt(), p.holdSetAt() == null ? null : "hold_set") : new Since(p.openedAt(), "problem_opened");
            all.add(item("PROBLEM:" + p.problemId(), Kind.PROBLEM, code, EXPLANATION.get(code) + " " + p.summary(),
                    hold ? "critical" : p.priority(), deliveredAt.get(p.loadId()), since, now, p.loadId(), references.get(p.loadId()),
                    roles, p.responsibleMembershipId(),
                    member == null ? List.of() : ProblemService.permittedActions(p, member, mayManage, mayRelease), null,
                    new References(p.problemId(), p.status(), null, List.of(), null)));
        }
        return new Built(all, loadAmounts, loadCurrencies);
    }

    /**
     * Applies the responsibility order: assignment (or the problem's responsible person), load owner, roles. A named
     * person counts only while active and while one of their roles can still resolve the item.
     */
    private List<Item> withOwnership(List<Item> items) {
        List<UUID> loadIds = items.stream().map(Item::loadId).distinct().toList();
        Map<String, WorkOwnershipStore.Assignment> assignments = ownership.assignmentsOfLoads(loadIds);
        Map<UUID, WorkOwnershipStore.LoadOwner> owners = ownership.ownersOfLoads(loadIds);
        Map<UUID, Set<String>> roles = items.isEmpty() ? Map.of() : ownership.rolesOfActiveMembers();
        List<Item> out = new ArrayList<>();
        for (Item i : items) {
            WorkOwnershipStore.Assignment a = assignments.get(i.id());
            WorkOwnershipStore.LoadOwner o = owners.get(i.loadId());
            UUID assigned = a == null ? null : a.assignee();
            String basis = "assignment";
            if (assigned == null && i.kind() == Kind.PROBLEM) {
                assigned = i.assignedMembershipId(); // the problem's responsible person
                basis = "problem_responsible";
            }
            boolean inactive = false;
            boolean cannotAct = false;
            if (assigned != null) {
                Set<String> r = roles.get(assigned);
                if (r == null) {
                    inactive = true;
                    assigned = null;
                } else if (i.responsibleRoles().stream().noneMatch(r::contains)) {
                    cannotAct = true;
                    assigned = null;
                }
            }
            UUID owner = o == null ? null : o.owner();
            if (owner != null) {
                Set<String> r = roles.get(owner);
                // The flags describe a fallback that happened: when an assignment covers the item, the load owner
                // is not used, so a load owner who can't act on it is not reported.
                if (r == null) {
                    inactive |= assigned == null;
                    owner = null;
                } else if (i.responsibleRoles().stream().noneMatch(r::contains)) {
                    cannotAct |= assigned == null;
                    owner = null;
                }
            }
            UUID responsible = assigned != null ? assigned : owner;
            String used = assigned != null ? basis : owner != null ? "load_owner" : "roles";
            out.add(i.withOwnership(assigned, owner, responsible, used, inactive, cannotAct, a == null ? 0 : a.version()));
        }
        return out;
    }

    private static boolean inView(Item i, View view, WorkOwnershipStore.Me me) {
        return switch (view) {
            case ALL -> true;
            case MINE -> me.member() != null && me.member().equals(i.responsibleMembershipId());
            case TEAM -> i.responsibleRoles().stream().anyMatch(me.roles()::contains);
            case UNASSIGNED -> i.responsibleMembershipId() == null;
            case WAITING -> i.responsibleMembershipId() != null && !i.responsibleMembershipId().equals(me.member());
        };
    }

    // ---- helpers ----------------------------------------------------------------------------------------

    private static Kind kind(Readiness.Code code) {
        return switch (code) {
            case POD_MISSING, REQUIRED_DOCUMENT_MISSING -> Kind.DOCUMENT;
            case LINE_HAUL_MISSING, CHARGES_PENDING, CURRENCY_MISMATCH, CHARGE_EVIDENCE_MISSING -> Kind.CHARGE;
            default -> Kind.CUSTOMER;
        };
    }

    private static String explanation(Readiness.Code code, String document) {
        String text = EXPLANATION.getOrDefault(code.name(), "This load has a billing blocker.");
        return document == null ? text : text + " Missing: " + document + ".";
    }

    private static long hours(Instant since, Instant now) {
        return since == null ? 0 : Math.max(0, Duration.between(since, now).toHours());
    }

    /** The affected charges of a charge check, per currency (approved and pending kept apart). */
    private static List<BillingReadiness.Amount> chargeAmounts(BillingReadiness.CheckView check) {
        if (check.charges().isEmpty()) {
            return List.of();
        }
        Map<String, BigDecimal[]> sums = new TreeMap<>();
        for (BillingReadiness.ChargeActions c : check.charges()) {
            BigDecimal[] sum = sums.computeIfAbsent(c.currency(), k -> new BigDecimal[] {BigDecimal.ZERO.setScale(2), BigDecimal.ZERO.setScale(2)});
            int slot = c.status().equals("approved") ? 0 : 1;
            sum[slot] = sum[slot].add(new BigDecimal(c.amount()));
        }
        return sums.entrySet().stream()
                .map(e -> new BillingReadiness.Amount(e.getKey(), e.getValue()[0].toPlainString(), e.getValue()[1].toPlainString())).toList();
    }

    /**
     * Blocked revenue: open charges of the distinct loads that have at least one financial blocker in the list, per
     * currency (only {@code currency} when filtered), each load once, approved and pending apart.
     */
    private static List<BillingReadiness.Amount> blocked(List<Item> items, Map<UUID, List<BillingReadiness.Amount>> loadAmounts,
            String currency) {
        Map<String, BigDecimal[]> sums = new TreeMap<>();
        Set<UUID> seen = new HashSet<>();
        for (Item i : items) {
            if (!i.financial() || !seen.add(i.loadId())) {
                continue;
            }
            for (BillingReadiness.Amount a : loadAmounts.getOrDefault(i.loadId(), List.of())) {
                if (currency != null && !currency.equals(a.currency())) {
                    continue;
                }
                BigDecimal[] sum = sums.computeIfAbsent(a.currency(), k -> new BigDecimal[] {BigDecimal.ZERO.setScale(2), BigDecimal.ZERO.setScale(2)});
                sum[0] = sum[0].add(new BigDecimal(a.approved()));
                sum[1] = sum[1].add(new BigDecimal(a.pending()));
            }
        }
        return sums.entrySet().stream()
                .map(e -> new BillingReadiness.Amount(e.getKey(), e.getValue()[0].toPlainString(), e.getValue()[1].toPlainString())).toList();
    }

    /**
     * G-6: the billing customer's name on every item, for callers with {@code customers.view} (two queries for the whole
     * list); null for everyone else, so search can't find what the caller can't see.
     */
    private List<Item> withCustomers(List<Item> items, Viewer viewer) {
        if (items.isEmpty() || !viewer.allow(Permission.CUSTOMERS_VIEW)) {
            return items;
        }
        Map<UUID, UUID> orders = loads.ordersOfLoads(items.stream().map(Item::loadId).distinct().toList());
        Map<UUID, CustomerService.CustomerView> payers = customers.customersOfOrders(new HashSet<>(orders.values()));
        return items.stream().map(i -> {
            CustomerService.CustomerView c = payers.get(orders.get(i.loadId()));
            return c == null ? i : i.withCustomer(c.legalName());
        }).toList();
    }

    /** Lower case without accents, so "Fréight" and "FREIGHT" match the same text. */
    static String folded(String text) {
        return java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(java.util.Locale.ROOT);
    }

    private static boolean found(Item i, String query) {
        String haystack = folded(String.join(" ", i.loadReference() == null ? "" : i.loadReference(), i.code().replace('_', ' '),
                i.customerName() == null ? "" : i.customerName()));
        return java.util.Arrays.stream(folded(query).split("\\s+")).filter(w -> !w.isEmpty()).allMatch(haystack::contains);
    }

    private static boolean matches(Item i, Filter f, Map<UUID, Set<String>> loadCurrencies) {
        if (f == null) {
            return true;
        }
        if (f.query() != null && !found(i, f.query())) {
            return false;
        }
        return (f.codes() == null || f.codes().contains(i.code()))
                && (f.kind() == null || f.kind() == i.kind())
                && (f.priority() == null || f.priority().equals(i.priority()))
                && (f.loadId() == null || f.loadId().equals(i.loadId()))
                && (f.actionable() == null || f.actionable() == !i.permittedActions().isEmpty())
                && (f.currency() == null || loadCurrencies.getOrDefault(i.loadId(), Set.of()).contains(f.currency()));
    }

    /** When a blocker began, and which record says so; both null when no record does. */
    private record Since(Instant at, String source) {
    }

    /**
     * From source records only: pending charges since their first proposal; missing evidence since the charge was
     * last saved; a currency mismatch since the later of the charge's last save and the order's current terms. Other
     * blockers have no record of their own start, so they fall back to delivery.
     */
    private static Since since(BillingReadiness.CheckView check, BillingReadiness.Item load) {
        List<BillingReadiness.ChargeActions> charges = check.charges();
        switch (check.code()) {
            case CHARGES_PENDING -> {
                return earliest(charges.stream().map(BillingReadiness.ChargeActions::proposedAt).toList(), "charge_proposed");
            }
            case CHARGE_EVIDENCE_MISSING -> {
                return earliest(charges.stream().map(BillingReadiness.ChargeActions::changedAt).toList(), "charge_saved");
            }
            case CURRENCY_MISMATCH -> {
                Since saved = earliest(charges.stream().map(BillingReadiness.ChargeActions::changedAt).toList(), "charge_or_terms_saved");
                if (saved.at() == null || load.termsCreatedAt() == null) {
                    return new Since(null, null);
                }
                return new Since(saved.at().isAfter(load.termsCreatedAt()) ? saved.at() : load.termsCreatedAt(), saved.source());
            }
            default -> {
                return new Since(null, null);
            }
        }
    }

    private static Since earliest(List<Instant> times, String source) {
        if (times.isEmpty() || times.stream().anyMatch(java.util.Objects::isNull)) {
            return new Since(null, null);
        }
        return new Since(times.stream().min(Comparator.naturalOrder()).orElseThrow(), source);
    }

    private static Item item(String id, Kind kind, String code, String explanation, String priority, Instant deliveredAt, Since since,
            Instant now, UUID loadId, String loadReference, List<String> roles, UUID assigned, List<String> actions,
            List<BillingReadiness.Amount> amounts, References references) {
        boolean known = since.at() != null;
        Instant from = known ? since.at() : deliveredAt;
        return new Item(id, kind, code, explanation, priority, deliveredAt, since.at(), since.source(),
                known ? "blocker" : deliveredAt != null ? "delivery" : null, hours(from, now), loadId, loadReference, roles, assigned,
                actions, amounts, references, null, null, "roles", false, false, 0, null);
    }

    /** Deterministic: every order ends with the item ID, which is unique. */
    private static Comparator<Item> order(Sort sort) {
        Comparator<Item> byId = Comparator.comparing(Item::id);
        Comparator<Item> oldest = Comparator.comparing(Item::ageFrom, Comparator.nullsLast(Comparator.naturalOrder()));
        Comparator<Item> byLoad = Comparator.comparing(Item::loadReference, Comparator.nullsLast(Comparator.naturalOrder()));
        return switch (sort == null ? Sort.PRIORITY : sort) {
            case PRIORITY -> Comparator.<Item>comparingInt(i -> RANK.getOrDefault(i.priority(), 3)).thenComparing(oldest).thenComparing(byLoad)
                    .thenComparing(byId);
            case AGE -> oldest.thenComparing(byLoad).thenComparing(byId);
            case LOAD -> byLoad.thenComparing(oldest).thenComparing(byId);
        };
    }

    private static List<String> roles(Permission permission) {
        return RolePermissions.matrix().entrySet().stream().filter(e -> e.getValue().contains(permission)).map(Map.Entry::getKey)
                .sorted().toList();
    }

    private static List<String> union(List<String> a, List<String> b) {
        Set<String> all = new java.util.TreeSet<>(a);
        all.addAll(b);
        return List.copyOf(all);
    }
}
