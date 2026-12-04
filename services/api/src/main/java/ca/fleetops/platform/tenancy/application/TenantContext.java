package ca.fleetops.platform.tenancy.application;

import java.util.Optional;
import java.util.function.Supplier;

import org.springframework.transaction.support.TransactionSynchronizationManager;

import ca.fleetops.platform.tenancy.domain.TenantId;
import ca.fleetops.platform.tenancy.domain.UserId;

/**
 * Who the current piece of work runs for (SEC-01, SEC-02, FND-09).
 *
 * <p>Code never sets this from a request. {@link MembershipGate} sets it after checking the signed-in
 * person's active membership; every database transaction started inside then carries that tenant
 * (see {@code TenantAwareTransactionManager}). Outside a tenant, transactions see no tenant rows.
 *
 * <p>Two rules keep a tenant from leaking or changing half-way: the tenant must be set <em>before</em>
 * a transaction starts, and code running for one tenant cannot switch to another.
 */
public final class TenantContext {

    /** The organization and person for the current thread; either may be absent. */
    public record Current(Optional<TenantId> organization, Optional<UserId> user) {
        static final Current NONE = new Current(Optional.empty(), Optional.empty());
    }

    private static final ThreadLocal<Current> CURRENT = ThreadLocal.withInitial(() -> Current.NONE);

    private TenantContext() {
    }

    public static Current current() {
        return CURRENT.get();
    }

    /**
     * Runs {@code work} for the given organization and person, then restores what was there before.
     * Package-private on purpose: application code goes through {@link MembershipGate}.
     */
    static <T> T callAs(TenantId organization, UserId user, Supplier<T> work) {
        Current before = CURRENT.get();
        Optional<TenantId> org = Optional.ofNullable(organization);
        if (before.organization().isPresent() && !before.organization().equals(org)) {
            throw new IllegalStateException("Work for one organization cannot switch to another");
        }
        if (TransactionSynchronizationManager.isActualTransactionActive() && !before.organization().equals(org)) {
            throw new IllegalStateException("Set the organization before starting a transaction, not inside one");
        }
        CURRENT.set(new Current(org, Optional.ofNullable(user)));
        try {
            return work.get();
        } finally {
            if (before == Current.NONE) {
                CURRENT.remove();
            } else {
                CURRENT.set(before);
            }
        }
    }
}
