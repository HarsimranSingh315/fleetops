package ca.fleetops.platform.membership.application;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.platform.authorization.RolePermissions;

/**
 * Who may grant which roles (ID-3, PLT-04; identity plan 10.4).
 * <ul>
 *   <li>Who may manage people at all comes from the ID-4 matrix ({@link RolePermissions}).</li>
 *   <li>An owner may grant any of the {@link #GRANTABLE} roles; an admin any of them except owner.</li>
 *   <li>{@code driver} is not granted here: driver onboarding comes with the driver app (CR-25).</li>
 * </ul>
 */
public final class Roles {

    public static final String OWNER = "owner";
    public static final String ADMIN = "admin";
    public static final Set<String> GRANTABLE = Set.of(OWNER, ADMIN, "dispatcher", "support", "accounting", "manager");

    private Roles() {
    }

    /**
     * Refuses unless the caller's roles grant {@code permission} (ID-4 matrix). Called inside the
     * transaction that writes, with roles read in that transaction, so a concurrent role change can't
     * leave a stale decision in effect.
     */
    public static void require(Collection<String> callerRoles, Permission permission) {
        if (!RolePermissions.allows(callerRoles, permission)) {
            throw new MembershipProblem(MembershipProblem.Kind.NOT_ALLOWED);
        }
    }

    /** The requested roles, checked and without duplicates; refused when empty or unknown. */
    public static List<String> checked(Collection<String> requested) {
        if (requested == null || requested.isEmpty()) {
            throw new MembershipProblem(MembershipProblem.Kind.INVALID_REQUEST);
        }
        Set<String> roles = new LinkedHashSet<>();
        for (String role : requested) {
            if (role == null || !GRANTABLE.contains(role)) {
                throw new MembershipProblem(MembershipProblem.Kind.INVALID_REQUEST);
            }
            roles.add(role);
        }
        return List.copyOf(roles);
    }

    /**
     * Refuses when the caller lacks {@code permission}, or would grant or take away the owner role without
     * being an owner (owner-only rule on top of the matrix).
     */
    public static void requireMayGrant(Collection<String> callerRoles, Collection<String> roles, Permission permission) {
        require(callerRoles, permission);
        if (roles.contains(OWNER) && !callerRoles.contains(OWNER)) {
            throw new MembershipProblem(MembershipProblem.Kind.NOT_ALLOWED);
        }
    }
}
