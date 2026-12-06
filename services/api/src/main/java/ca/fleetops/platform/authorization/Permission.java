package ca.fleetops.platform.authorization;

/**
 * What a member may do (ID-4, SEC-07). Each business module adds its own permissions here in its own pull
 * request, with the roles that hold them in {@link RolePermissions} and in
 * {@code docs/engineering/permission-matrix.md}.
 */
public enum Permission {
    PROFILE_READ("profile.read"),
    INVITATIONS_MANAGE("invitations.manage"),
    MEMBERS_MANAGE("members.manage"),
    MEMBERSHIP_LEAVE("membership.leave");

    private final String key;

    Permission(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }
}
