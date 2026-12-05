package ca.fleetops.platform.membership.application;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Who may grant which roles (ID-3, PLT-04; identity plan 10.4).
 * <ul>
 *   <li>Only owners and admins manage people.</li>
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

    public static boolean managesPeople(Collection<String> callerRoles) {
        return callerRoles.contains(OWNER) || callerRoles.contains(ADMIN);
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

    /** Refuses when the caller may not grant (or take away) any of these roles. */
    public static void requireMayGrant(Collection<String> callerRoles, Collection<String> roles) {
        if (!managesPeople(callerRoles) || (roles.contains(OWNER) && !callerRoles.contains(OWNER))) {
            throw new MembershipProblem(MembershipProblem.Kind.NOT_ALLOWED);
        }
    }
}
