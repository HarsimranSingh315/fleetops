package ca.fleetops.billing.application;

import java.util.Set;
import java.util.UUID;

import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.platform.authorization.RolePermissions;

/**
 * Whose eyes readiness and the action-required list are computed for (#153 review): the signed-in member, or a person
 * someone wants to assign work to. Permissions come from the person's current roles in the selected organization,
 * exactly as {@code CurrentPermissions} does for the signed-in member. An inactive member has no roles, so no
 * permissions.
 */
public record Viewer(UUID member, Set<String> roles) {

    public boolean allow(Permission permission) {
        return member != null && RolePermissions.allows(roles, permission);
    }
}
