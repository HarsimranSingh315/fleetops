package ca.fleetops.platform.tenancy.application;

/**
 * Refused: not an active member, membership suspended or removed, account disabled, organization
 * closed or unknown. Deliberately says nothing more, so the API answers 404 the same way for all of
 * them and reveals nothing (SEC-01, CR-28).
 */
public final class TenantAccessDenied extends RuntimeException {

    public TenantAccessDenied() {
        super("Not found");
    }

    /** Throws the TenantAccessDenied hidden in {@code e}'s causes, if there is one; otherwise returns. */
    public static void rethrowIfCause(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof TenantAccessDenied denied) {
                throw denied;
            }
        }
    }
}
