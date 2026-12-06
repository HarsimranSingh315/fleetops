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
    private static final Set<Permission> PEOPLE_MANAGERS = EnumSet.of(Permission.PROFILE_READ, Permission.MEMBERSHIP_LEAVE,
            Permission.INVITATIONS_MANAGE, Permission.MEMBERS_MANAGE);

    static final Map<String, Set<Permission>> MATRIX = Map.of(
            "owner", PEOPLE_MANAGERS,
            "admin", PEOPLE_MANAGERS,
            "manager", EVERY_MEMBER,
            "dispatcher", EVERY_MEMBER,
            "support", EVERY_MEMBER,
            "accounting", EVERY_MEMBER,
            "driver", EVERY_MEMBER);

    private RolePermissions() {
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
