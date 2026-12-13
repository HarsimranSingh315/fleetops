package ca.fleetops.billing.application;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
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
 * amounts. Amounts are never added across currencies (CR-17), and the page's blocked totals count each load once.
 * Priorities are defaults pending carrier validation (UX-01); nothing about tax is assumed.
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

    /** Filters; null means "any". {@code actionable}: only items the caller can act on now. */
    public record Filter(Set<String> codes, Kind kind, String priority, UUID loadId, Boolean actionable, String currency) {
    }

    /**
     * One thing to do. {@code id} is stable for as long as the blocker exists (code, load and, where it applies, the
     * problem or document type). {@code assignedMembershipId} is the named person when there is one (today: a problem's
     * responsible person). {@code amounts} are the affected charges only, per currency, and only for callers with
     * billing access (otherwise null); never add them up across items, use the page's {@code blocked} totals.
     */
    public record Item(String id, Kind kind, String code, String explanation, String priority, Instant since, long ageHours,
            UUID loadId, String loadReference, List<String> responsibleRoles, UUID assignedMembershipId, List<String> permittedActions,
            List<BillingReadiness.Amount> amounts, References references) {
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
            boolean financialDetails) {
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

    public ActionRequired(TransactionTemplate transactions, CurrentPermissions permissions, BillingReadiness readiness,
            ProblemService problems, LoadBoard loads) {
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
            boolean financial = permissions.allow(Permission.BILLING_READ);
            Instant now = Instant.now();
            List<Item> all = new ArrayList<>();
            Map<UUID, List<BillingReadiness.Amount>> loadAmounts = new HashMap<>();

            // Problems, on any load (one item each).
            List<ProblemService.OpenProblem> open = problems.allOpenProblems();
            Map<UUID, String> references = loads.orderReferences(open.stream().map(ProblemService.OpenProblem::loadId).distinct().toList());
            UUID member = open.isEmpty() ? null : problems.currentMemberOrNull();
            boolean mayManage = permissions.allow(Permission.PROBLEMS_MANAGE);
            boolean mayRelease = permissions.allow(Permission.BILLING_HOLD_RELEASE);
            for (ProblemService.OpenProblem p : open) {
                boolean hold = p.billingImpact().equals("hold");
                String code = hold ? "BILLING_HOLD" : "PROBLEM_OPEN";
                List<String> roles = hold && !p.status().equals("open") ? RELEASE_ROLES : hold ? union(PROBLEM_ROLES, RELEASE_ROLES) : PROBLEM_ROLES;
                all.add(new Item(code + ":" + p.problemId(), Kind.PROBLEM, code, EXPLANATION.get(code) + " " + p.summary(),
                        hold ? "critical" : p.priority(), p.openedAt(), hours(p.openedAt(), now), p.loadId(), references.get(p.loadId()),
                        roles, p.responsibleMembershipId(),
                        member == null ? List.of() : ProblemService.permittedActions(p, member, mayManage, mayRelease), null,
                        new References(p.problemId(), p.status(), null, List.of(), null)));
            }

            // Readiness blockers of delivered loads (problem checks excluded: listed above).
            for (BillingReadiness.Item load : readiness.allDelivered()) {
                loadAmounts.put(load.loadId(), load.amounts());
                for (BillingReadiness.CheckView check : load.checks()) {
                    if (check.state() != Readiness.State.BLOCKER || SHOWN_AS_PROBLEMS.contains(check.code())) {
                        continue;
                    }
                    if (!financial && !OPERATIONAL.contains(check.code())) {
                        continue;
                    }
                    String document = check.code() == Readiness.Code.REQUIRED_DOCUMENT_MISSING ? check.details().getFirst() : null;
                    String id = check.code() + ":" + load.loadId() + (document == null ? "" : ":" + document);
                    all.add(new Item(id, kind(check.code()), check.code().name(), explanation(check.code(), document),
                            PRIORITY.getOrDefault(check.code(), "normal"), load.deliveredAt(), hours(load.deliveredAt(), now), load.loadId(),
                            load.orderReference(), check.responsibleRoles(), null, check.permittedActions(),
                            financial ? chargeAmounts(check) : null,
                            new References(null, null, document, check.chargeIds(), load.customerId())));
                }
            }

            List<Item> filtered = all.stream().filter(i -> matches(i, filter)).sorted(order(sort)).toList();
            int from = (int) Math.min((long) page * size, filtered.size());
            int to = Math.min(from + size, filtered.size());
            Map<String, Integer> counts = new TreeMap<>();
            filtered.forEach(i -> counts.merge(i.code(), 1, Integer::sum));
            return new Page(page, size, filtered.size(), filtered.subList(from, to), financial ? blocked(filtered, loadAmounts) : null,
                    counts, financial);
        });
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

    /** Open charges of the distinct loads in the list, per currency; each load once. */
    private static List<BillingReadiness.Amount> blocked(List<Item> items, Map<UUID, List<BillingReadiness.Amount>> loadAmounts) {
        Map<String, BigDecimal[]> sums = new TreeMap<>();
        Set<UUID> seen = new HashSet<>();
        for (Item i : items) {
            if (!seen.add(i.loadId())) {
                continue;
            }
            for (BillingReadiness.Amount a : loadAmounts.getOrDefault(i.loadId(), List.of())) {
                BigDecimal[] sum = sums.computeIfAbsent(a.currency(), k -> new BigDecimal[] {BigDecimal.ZERO.setScale(2), BigDecimal.ZERO.setScale(2)});
                sum[0] = sum[0].add(new BigDecimal(a.approved()));
                sum[1] = sum[1].add(new BigDecimal(a.pending()));
            }
        }
        return sums.entrySet().stream()
                .map(e -> new BillingReadiness.Amount(e.getKey(), e.getValue()[0].toPlainString(), e.getValue()[1].toPlainString())).toList();
    }

    private static boolean matches(Item i, Filter f) {
        if (f == null) {
            return true;
        }
        return (f.codes() == null || f.codes().contains(i.code()))
                && (f.kind() == null || f.kind() == i.kind())
                && (f.priority() == null || f.priority().equals(i.priority()))
                && (f.loadId() == null || f.loadId().equals(i.loadId()))
                && (f.actionable() == null || f.actionable() == !i.permittedActions().isEmpty())
                && (f.currency() == null || (i.amounts() != null && i.amounts().stream().anyMatch(a -> a.currency().equals(f.currency()))));
    }

    /** Deterministic: every order ends with the item ID, which is unique. */
    private static Comparator<Item> order(Sort sort) {
        Comparator<Item> byId = Comparator.comparing(Item::id);
        Comparator<Item> oldest = Comparator.comparing(Item::since, Comparator.nullsLast(Comparator.naturalOrder()));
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
