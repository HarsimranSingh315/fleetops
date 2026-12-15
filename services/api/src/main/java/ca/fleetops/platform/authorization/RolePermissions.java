package ca.fleetops.platform.authorization;

import java.util.Collection;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * The permission matrix (ID-4, SEC-07; founder-approved table on issue #19, 5 Dec 2026). Deny by default:
 * a role or permission not listed here grants nothing. Roles always come from PostgreSQL (the member's
 * current roles in the selected organization), never from token claims. Owner-only rules (granting or
 * removing owner, the last owner) are checked by the membership services on top of this.
 */
public final class RolePermissions {

    private static final Set<Permission> EVERY_MEMBER = EnumSet.of(Permission.PROFILE_READ, Permission.MEMBERSHIP_LEAVE);
    /** Owner and admin: people, plus orders and loads (WF-01 to WF-03) and billing readiness (WF-04 A1). */
    private static final Set<Permission> PEOPLE_MANAGERS = EnumSet.of(Permission.PROFILE_READ, Permission.MEMBERSHIP_LEAVE,
            Permission.INVITATIONS_MANAGE, Permission.MEMBERS_MANAGE, Permission.ORDERS_CREATE, Permission.LOADS_VIEW,
            Permission.LOADS_ASSIGN, Permission.LOADS_DISPATCH, Permission.BILLING_READ, Permission.CUSTOMERS_VIEW,
            Permission.CUSTOMERS_MANAGE, Permission.ORDERS_CUSTOMER, Permission.CHARGES_PROPOSE, Permission.PROBLEMS_MANAGE,
            Permission.WORK_LOAD_OWNER, Permission.WORK_ASSIGN, Permission.WORK_CLAIM, Permission.CHARGES_READ,
            Permission.DOCUMENTS_FINANCIAL_READ);
    /** Owner: everything owner and admin share, plus amending an order's commercial terms (WF-04 A2.1, founder 12 Dec 2026). */
    private static final Set<Permission> OWNERS = with(PEOPLE_MANAGERS, Permission.ORDERS_TERMS, Permission.CHARGES_APPROVE,
            Permission.BILLING_POLICY, Permission.BILLING_HOLD_RELEASE, Permission.DOCUMENTS_UPLOAD_RECEIPTS);
    /** Dispatchers create orders and assign drivers and trucks (WF-01 and WF-02, founder 6 Dec 2026). */
    private static final Set<Permission> DISPATCHERS = EnumSet.of(Permission.PROFILE_READ, Permission.MEMBERSHIP_LEAVE,
            Permission.ORDERS_CREATE, Permission.LOADS_VIEW, Permission.LOADS_ASSIGN, Permission.LOADS_DISPATCH,
            Permission.CUSTOMERS_VIEW, Permission.ORDERS_CUSTOMER, Permission.CHARGES_PROPOSE, Permission.PROBLEMS_MANAGE,
            Permission.WORK_LOAD_OWNER, Permission.WORK_CLAIM, Permission.CHARGES_READ, Permission.DOCUMENTS_FINANCIAL_READ);
    /** Manager, support and accounting see the board but don't create (WF-01, founder 6 Dec 2026). */
    private static final Set<Permission> OFFICE_VIEWERS = EnumSet.of(Permission.PROFILE_READ, Permission.MEMBERSHIP_LEAVE,
            Permission.LOADS_VIEW, Permission.PROBLEMS_MANAGE, Permission.WORK_CLAIM, Permission.DOCUMENTS_FINANCIAL_READ);
    /** Manager: the board, and customers read-only (WF-04 A2, #113). */
    private static final Set<Permission> MANAGERS = EnumSet.of(Permission.PROFILE_READ, Permission.MEMBERSHIP_LEAVE,
            Permission.LOADS_VIEW, Permission.CUSTOMERS_VIEW, Permission.PROBLEMS_MANAGE, Permission.BILLING_HOLD_RELEASE,
            Permission.WORK_LOAD_OWNER, Permission.WORK_ASSIGN, Permission.WORK_CLAIM, Permission.DOCUMENTS_FINANCIAL_READ);

    /** Accounting sees the board and billing readiness, read-only (WF-04 A1, founder 12 Dec 2026). */
    private static final Set<Permission> ACCOUNTING = EnumSet.of(Permission.PROFILE_READ, Permission.MEMBERSHIP_LEAVE,
            Permission.LOADS_VIEW, Permission.BILLING_READ, Permission.CUSTOMERS_VIEW, Permission.CUSTOMERS_MANAGE,
            Permission.ORDERS_CUSTOMER, Permission.ORDERS_TERMS, Permission.CHARGES_PROPOSE, Permission.CHARGES_APPROVE,
            Permission.PROBLEMS_MANAGE, Permission.DOCUMENTS_UPLOAD_RECEIPTS, Permission.WORK_CLAIM, Permission.CHARGES_READ,
            Permission.DOCUMENTS_FINANCIAL_READ);

    static final Map<String, Set<Permission>> MATRIX = Map.of(
            "owner", OWNERS,
            "admin", PEOPLE_MANAGERS,
            "manager", MANAGERS,
            "dispatcher", DISPATCHERS,
            "support", OFFICE_VIEWERS,
            "accounting", ACCOUNTING,
            "driver", EVERY_MEMBER);

    private RolePermissions() {
    }

    private static Set<Permission> with(Set<Permission> base, Permission... more) {
        Set<Permission> all = EnumSet.copyOf(base);
        all.addAll(java.util.List.of(more));
        return all;
    }

    /**
     * Permissions that only read (G-8). In a suspended organization every write is refused before any controller
     * runs (PLT-05, {@link AccessInterceptor}), so only these stay effective there. A permission not listed here counts
     * as a write: the safe default when a new permission is added.
     */
    public static final Set<Permission> READS = EnumSet.of(Permission.PROFILE_READ, Permission.LOADS_VIEW, Permission.BILLING_READ,
            Permission.CUSTOMERS_VIEW, Permission.CHARGES_READ, Permission.DOCUMENTS_FINANCIAL_READ);

    /**
     * G-8: the permission keys these roles grant in an organization with this status, sorted. Worked out from this
     * matrix (the same one every request is checked against); in an organization that isn't active, only
     * {@link #READS}. For showing what a person may do; the API still checks every request.
     */
    public static java.util.List<String> effective(Collection<String> roles, String organizationStatus) {
        boolean active = "active".equals(organizationStatus);
        return java.util.Arrays.stream(Permission.values()).filter(p -> allows(roles, p)).filter(p -> active || READS.contains(p))
                .map(Permission::key).sorted().toList();
    }

    /** True when any of the roles grants the permission. */
    public static boolean allows(Collection<String> roles, Permission permission) {
        for (String role : roles) {
            if (MATRIX.getOrDefault(role, Set.of()).contains(permission)) {
                return true;
            }
        }
        return false;
    }

    /** The roles this matrix knows (for the documentation check). */
    public static Map<String, Set<Permission>> matrix() {
        return MATRIX;
    }
}
