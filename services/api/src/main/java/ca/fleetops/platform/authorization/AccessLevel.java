package ca.fleetops.platform.authorization;

/** Who may call an endpoint at all (ID-4). The finer rules are permissions. */
public enum AccessLevel {
    /** No sign-in; the request itself must carry a secret (an invitation token). */
    PUBLIC,
    /** A valid signed-in identity, with or without a FleetOps account (accepting an invitation). */
    IDENTITY,
    /** A signed-in person with an active FleetOps account; the endpoint itself decides the rest. */
    ACCOUNT,
    /** An active member of the selected organization holding {@link Access#permission()}. */
    PERMISSION
}
