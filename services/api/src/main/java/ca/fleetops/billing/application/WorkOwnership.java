package ca.fleetops.billing.application;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.dispatch.application.LoadBoard;
import ca.fleetops.dispatch.application.ProblemService;
import ca.fleetops.platform.authorization.CurrentPermissions;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.platform.tenancy.application.TenantContext;

/**
 * Work ownership commands (#153; founder decisions on #153, 12 Dec 2026):
 * <ul>
 *   <li>a load's default owner: set or cleared with {@code work.load_owner} (owner, admin, manager, dispatcher);</li>
 *   <li>assign, reassign or unassign an action-required item to another person with {@code work.assign} (owner,
 *       admin, manager);</li>
 *   <li>claim an item nobody available holds, if you can act on it now, or give back your own, with {@code work.claim}.</li>
 * </ul>
 * <p>Visibility (#153 review): every command and the history apply the list's own rule. A person who can't see an
 * item (billing items need {@code billing.read}) gets 404 for it, so its history and reasons never leak.
 * <p>Eligibility (#153 review): an assignee must be able to take at least one action on <em>that item</em> now,
 * worked out for them by the same rules as the list (their roles, charge ownership, approval separation, who set a
 * hold), not just from their role in general. Responsibility is not authorization: being assigned grants nothing, and
 * every action is still checked against the person's own permissions when they take it. Commands run
 * inside the idempotent command's transaction, lock the load (so concurrent changes to the same load's work queue up),
 * and check the expected version (0 when nothing was recorded yet). The database keeps every version and audits it, and
 * refuses a person who isn't an active member of the organization.
 */
@Service
public class WorkOwnership {

    /** item ID: CODE:uuid or CODE:uuid:document_type (see {@link ActionRequired.Item}). */
    private static final Pattern ITEM = Pattern.compile(
            "^([A-Z_]{3,40}):([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})(:[a-z_]{2,40})?$");

    public record OwnerChange(UUID ownerMembershipId, Integer expectedVersion, String reason) {
    }

    public record AssignChange(UUID assigneeMembershipId, Integer expectedVersion, String reason) {
    }

    public record VersionOnly(Integer expectedVersion, String reason) {
    }

    /** The current state and full history of an item's assignment or of a load's owner. */
    public record Ownership(String itemId, UUID loadId, UUID person, String change, int version, List<WorkOwnershipStore.Change> history) {
    }

    public static final class Refusal extends RuntimeException {
        private final int status;

        public Refusal(int status, String code) {
            super(code);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final CurrentPermissions permissions;
    private final LoadBoard loads;
    private final ProblemService problems;
    private final ActionRequired actions;
    private final WorkOwnershipStore store;

    public WorkOwnership(JdbcTemplate jdbc, TransactionTemplate transactions, CurrentPermissions permissions, LoadBoard loads,
            ProblemService problems, ActionRequired actions, WorkOwnershipStore store) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.permissions = permissions;
        this.loads = loads;
        this.problems = problems;
        this.actions = actions;
        this.store = store;
    }

    public void require(Permission permission) {
        if (TenantContext.current().organization().isEmpty()) {
            throw new Refusal(400, "organization-required");
        }
        if (!permissions.allow(permission)) {
            throw new Refusal(403, "not-allowed");
        }
    }

    // ---- load owner ------------------------------------------------------------------------------------------

    public Ownership setLoadOwner(UUID load, OwnerChange c) {
        require(Permission.WORK_LOAD_OWNER);
        UUID me = me();
        lockLoad(load);
        WorkOwnershipStore.LoadOwner current = store.ownersOfLoads(List.of(load)).get(load);
        checkVersion(c == null ? null : c.expectedVersion(), current == null ? 0 : current.version());
        UUID owner = c.ownerMembershipId();
        if (owner != null && !store.activeMembers().contains(owner)) {
            throw new Refusal(400, "invalid-person");
        }
        String reason = reason(c.reason());
        if (current == null) {
            jdbc.update("INSERT INTO fleetops.load_owner (organization_id, load_id, owner_membership, reason, changed_by) "
                    + "VALUES (fleetops.current_org_id(), ?, ?, ?, ?)", load, owner, reason, me);
        } else {
            jdbc.update("UPDATE fleetops.load_owner SET owner_membership = ?, reason = ?, changed_by = ?, version = version + 1 WHERE load_id = ?",
                    owner, reason, me, load);
        }
        return loadOwnerView(load);
    }

    public Ownership loadOwner(UUID load) {
        return transactions.execute(tx -> {
            require(Permission.LOADS_VIEW);
            if (loads.currentStatus(load).isEmpty()) {
                throw new Refusal(404, "not-found");
            }
            return loadOwnerView(load);
        });
    }

    private Ownership loadOwnerView(UUID load) {
        WorkOwnershipStore.LoadOwner o = store.ownersOfLoads(List.of(load)).get(load);
        return new Ownership(null, load, o == null ? null : o.owner(), o == null ? null : o.owner() == null ? "cleared" : "set",
                o == null ? 0 : o.version(), store.loadOwnerHistory(load));
    }

    // ---- item assignment -------------------------------------------------------------------------------------

    /** Assign to someone (or unassign with no person). The item must be on the list now unless it is an unassignment. */
    public Ownership assign(String itemId, AssignChange c) {
        require(Permission.WORK_ASSIGN);
        UUID me = me();
        UUID load = loadOf(itemId);
        lockLoad(load);
        WorkOwnershipStore.Assignment current = store.assignmentsOfLoads(List.of(load)).get(itemId);
        checkVersion(c == null ? null : c.expectedVersion(), current == null ? 0 : current.version());
        UUID person = c.assigneeMembershipId();
        String change;
        if (person == null) {
            requireVisible(itemId);
            if (current == null || current.assignee() == null) {
                throw new Refusal(409, "not-assigned");
            }
            change = "unassigned";
        } else {
            item(load, itemId, store.viewer()); // the assigner must see it on the list now
            Viewer recipient = store.viewerOf(person);
            if (recipient.member() == null) {
                throw new Refusal(400, "invalid-person");
            }
            if (!canAct(load, itemId, recipient)) {
                throw new Refusal(409, "assignee-cannot-act");
            }
            change = current == null || current.assignee() == null ? "assigned" : "reassigned";
        }
        write(current, itemId, load, person, change, reason(c.reason()), me);
        return assignmentView(itemId, load);
    }

    /** Take an item nobody active holds, if you can act on it now. */
    public Ownership claim(String itemId, VersionOnly c) {
        require(Permission.WORK_CLAIM);
        UUID me = me();
        UUID load = loadOf(itemId);
        lockLoad(load);
        WorkOwnershipStore.Assignment current = store.assignmentsOfLoads(List.of(load)).get(itemId);
        checkVersion(c == null ? null : c.expectedVersion(), current == null ? 0 : current.version());
        ActionRequired.Item item = item(load, itemId, store.viewer());
        if (item.permittedActions().isEmpty()) {
            throw new Refusal(409, "cannot-act");
        }
        // Someone holds it only while they are active and can still act on it (permissions or the blocker may have
        // changed since they were assigned); otherwise it is free to claim.
        if (current != null && current.assignee() != null) {
            if (current.assignee().equals(me)) {
                throw new Refusal(409, "already-yours");
            }
            if (canAct(load, itemId, store.viewerOf(current.assignee()))) {
                throw new Refusal(409, "already-assigned");
            }
        }
        write(current, itemId, load, me, "claimed", reason(c.reason()), me);
        return assignmentView(itemId, load);
    }

    /** Give back an item assigned to you. */
    public Ownership release(String itemId, VersionOnly c) {
        require(Permission.WORK_CLAIM);
        UUID me = me();
        UUID load = loadOf(itemId);
        lockLoad(load);
        WorkOwnershipStore.Assignment current = store.assignmentsOfLoads(List.of(load)).get(itemId);
        checkVersion(c == null ? null : c.expectedVersion(), current == null ? 0 : current.version());
        requireVisible(itemId);
        if (current == null || !me.equals(current.assignee())) {
            // A problem's responsible person is part of the problem; change it on the problem, not here.
            boolean problemOwner = itemId.startsWith("PROBLEM:") && actions.itemsOfLoad(load, store.viewer()).stream()
                    .anyMatch(i -> i.id().equals(itemId) && me.equals(i.assignedMembershipId()) && "problem_responsible".equals(i.responsibleBasis()));
            throw new Refusal(409, problemOwner ? "change-problem-responsible" : "not-yours");
        }
        write(current, itemId, load, null, "released", reason(c.reason()), me);
        return assignmentView(itemId, load);
    }

    public Ownership assignment(String itemId) {
        return transactions.execute(tx -> {
            require(Permission.LOADS_VIEW);
            UUID load = loadOf(itemId);
            requireVisible(itemId);
            return assignmentView(itemId, load);
        });
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    private void write(WorkOwnershipStore.Assignment current, String itemId, UUID load, UUID person, String change, String reason, UUID me) {
        if (current == null) {
            jdbc.update("INSERT INTO fleetops.work_assignment (organization_id, item_key, load_id, assignee_membership, change, reason, changed_by) "
                    + "VALUES (fleetops.current_org_id(), ?, ?, ?, ?, ?, ?)", itemId, load, person, change, reason, me);
        } else {
            jdbc.update("UPDATE fleetops.work_assignment SET assignee_membership = ?, change = ?, reason = ?, changed_by = ?, "
                    + "version = version + 1 WHERE item_key = ?", person, change, reason, me, itemId);
        }
    }

    private Ownership assignmentView(String itemId, UUID load) {
        WorkOwnershipStore.Assignment a = store.assignmentsOfLoads(List.of(load)).get(itemId);
        return new Ownership(itemId, load, a == null ? null : a.assignee(), a == null ? null : a.change(), a == null ? 0 : a.version(),
                store.assignmentHistory(itemId));
    }

    private ActionRequired.Item item(UUID load, String itemId, Viewer viewer) {
        return actions.itemsOfLoad(load, viewer).stream().filter(i -> i.id().equals(itemId)).findFirst()
                .orElseThrow(() -> new Refusal(404, "not-found"));
    }

    /** At most this many office members are judged for one item (G-5); no carrier is near it. */
    static final int MAX_MEMBERS = 500;

    /** One person in the assign dialog: whether they can take the item now, and if not, why. */
    public record Candidate(UUID membershipId, String displayName, List<String> roles, boolean eligible, String reason,
            boolean current) {
    }

    public record EligibleAssignees(String itemId, int assignmentVersion, List<Candidate> people) {
    }

    /**
     * G-5: every active office member, with whether {@link #assign} would accept them for this item, by the same rule
     * ({@link #canAct}). {@code reason} when not: {@code cannot-see} (the item is hidden from them), {@code set-this-hold}
     * (they set the hold, so can't release it), {@code cannot-act} (anything else). A charge's proposer is never refused
     * for proposing it: they can always withdraw it, so they can act. The caller needs {@code work.assign} and must see the
     * item, as for assign; otherwise 404. Advice for the screen: assign checks again.
     */
    public EligibleAssignees eligibleAssignees(String itemId) {
        return transactions.execute(status -> {
            require(Permission.WORK_ASSIGN);
            UUID load = loadOf(itemId);
            // The load's facts are read once; every person below is judged against them without database work
            // (G-5 performance), by the same rules as the list and as assign.
            ActionRequired.LoadFacts facts = actions.factsOfLoad(load);
            ActionRequired.Item item = actions.actionsOfLoad(facts, store.viewer()).stream().filter(i -> i.id().equals(itemId))
                    .findFirst().orElseThrow(() -> new Refusal(404, "not-found")); // the assigner must see it, as for assign
            WorkOwnershipStore.Assignment current = store.assignmentsOfLoads(List.of(load)).get(itemId);
            List<WorkOwnershipStore.Person> members = store.officeMembers(MAX_MEMBERS + 1);
            if (members.size() > MAX_MEMBERS) {
                throw new Refusal(422, "too-many-members");
            }
            UUID holdSetter = item.references().problemId() == null ? null
                    : facts.problems().stream()
                            .filter(p -> p.problemId().equals(item.references().problemId())).map(ProblemService.OpenProblem::holdSetBy)
                            .filter(java.util.Objects::nonNull).findFirst().orElse(null);
            List<Candidate> people = new java.util.ArrayList<>();
            for (WorkOwnershipStore.Person m : members) {
                Viewer person = new Viewer(m.membershipId(), m.roles());
                String reason;
                if (!ActionRequired.visible(itemId, person)) {
                    reason = "cannot-see";
                } else if (item.responsibleRoles().stream().noneMatch(m.roles()::contains)) {
                    reason = "cannot-act"; // no role of theirs resolves it: no need to work out the list for them
                } else if (canAct(facts, itemId, person)) {
                    reason = null;
                } else if (m.membershipId().equals(holdSetter)) {
                    reason = "set-this-hold";
                } else {
                    reason = "cannot-act";
                }
                people.add(new Candidate(m.membershipId(), m.displayName(), m.roles().stream().sorted().toList(), reason == null, reason,
                        current != null && m.membershipId().equals(current.assignee())));
            }
            return new EligibleAssignees(itemId, current == null ? 0 : current.version(), List.copyOf(people));
        });
    }

    /** A name for a membership ID, for the work list and its history (G-5). */
    public record PersonName(UUID membershipId, String displayName, boolean active) {
    }

    /** G-5: names of the people the work list can name; needs {@code loads.view}. */
    public List<PersonName> people() {
        return transactions.execute(status -> {
            require(Permission.LOADS_VIEW);
            return store.people(2 * MAX_MEMBERS).stream().map(p -> new PersonName(p.membershipId(), p.displayName(), p.active())).toList();
        });
    }

    /** Whether this person could take at least one action on this item now (worked out for them, not for the caller). */
    private boolean canAct(UUID load, String itemId, Viewer person) {
        return person.member() != null && canAct(actions.factsOfLoad(load), itemId, person);
    }

    /** The same, against facts already read: no database work, so it can run for many people. */
    private boolean canAct(ActionRequired.LoadFacts facts, String itemId, Viewer person) {
        return person.member() != null && actions.actionsOfLoad(facts, person).stream()
                .anyMatch(i -> i.id().equals(itemId) && !i.permittedActions().isEmpty());
    }

    /** 404 for an item the caller may not see at all (the list's own rule), even if it is no longer on the list. */
    private void requireVisible(String itemId) {
        if (!ActionRequired.visible(itemId, store.viewer())) {
            throw new Refusal(404, "not-found");
        }
    }

    /** The load an item belongs to; 404 for a malformed ID or another organization's record. */
    private UUID loadOf(String itemId) {
        Matcher m = itemId == null ? null : ITEM.matcher(itemId);
        if (m == null || !m.matches()) {
            throw new Refusal(404, "not-found");
        }
        UUID id = UUID.fromString(m.group(2));
        Optional<UUID> load = m.group(1).equals("PROBLEM") ? problems.loadOfProblem(id)
                : loads.currentStatus(id).map(status -> id);
        return load.orElseThrow(() -> new Refusal(404, "not-found"));
    }

    private void lockLoad(UUID load) {
        loads.lockedStatus(load).orElseThrow(() -> new Refusal(404, "not-found"));
    }

    private static void checkVersion(Integer expected, int current) {
        if (expected == null || expected != current) {
            throw new Refusal(409, "stale-version");
        }
    }

    private static String reason(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String stripped = value.strip();
        if (stripped.length() > 300 || stripped.chars().anyMatch(ch -> ch < 0x20)) {
            throw new Refusal(400, "invalid-reason");
        }
        return stripped;
    }

    private UUID me() {
        UUID member = store.me().member();
        if (member == null) {
            throw new Refusal(403, "not-allowed");
        }
        return member;
    }
}
