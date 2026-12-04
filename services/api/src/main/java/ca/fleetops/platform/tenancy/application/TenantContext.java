package ca.fleetops.platform.tenancy.application;

import java.util.Optional;
import java.util.function.Supplier;

import org.springframework.transaction.support.TransactionSynchronizationManager;

import ca.fleetops.platform.tenancy.domain.ExternalIdentity;
import ca.fleetops.platform.tenancy.domain.TenantId;
import ca.fleetops.platform.tenancy.domain.UserId;

/**
 * Who the current piece of work runs for (SEC-01, SEC-02, FND-09, CR-28).
 *
 * <p>Code never sets this from a request. {@link IdentityResolver} sets the identity only from a
 * validated access token; {@link MembershipGate} sets organization and person after checking an active
 * membership. Every database transaction started inside carries these values (see
 * {@code TenantAwareTransactionManager}); outside, transactions see no tenant rows.
 *
 * <p>Rules that keep a tenant from leaking or changing half-way: values must be set <em>before</em> a
 * transaction starts; work for one organization or person can't switch to another; everything is
 * cleared afterwards.
 */
public final class TenantContext {

    /** The organization, person and identity for the current thread; any may be absent. */
    public record Current(Optional<TenantId> organization, Optional<UserId> user, Optional<ExternalIdentity> identity) {
        static final Current NONE = new Current(Optional.empty(), Optional.empty(), Optional.empty());
    }

    private static final ThreadLocal<Current> CURRENT = ThreadLocal.withInitial(() -> Current.NONE);

    private TenantContext() {
    }

    public static Current current() {
        return CURRENT.get();
    }

    /** Runs {@code work} for an organization and person. Application code goes through {@link MembershipGate}. */
    static <T> T callAs(TenantId organization, UserId user, Supplier<T> work) {
        Current before = CURRENT.get();
        Optional<TenantId> org = Optional.ofNullable(organization);
        Optional<UserId> person = Optional.ofNullable(user);
        if (before.organization().isPresent() && !before.organization().equals(org)) {
            throw new IllegalStateException("Work for one organization cannot switch to another");
        }
        if (before.user().isPresent() && !before.user().equals(person)) {
            throw new IllegalStateException("Work for one person cannot switch to another");
        }
        if (before.identity().isPresent()) {
            throw new IllegalStateException("Identity lookup cannot run tenant work");
        }
        if (TransactionSynchronizationManager.isActualTransactionActive() && !before.equals(new Current(org, person, Optional.empty()))) {
            throw new IllegalStateException("Set the organization before starting a transaction, not inside one");
        }
        return run(new Current(org, person, Optional.empty()), before, work);
    }

    /** Runs an identity lookup ({@link IdentityResolver}) with nothing else set. */
    static <T> T callAsIdentity(ExternalIdentity identity, Supplier<T> work) {
        Current before = CURRENT.get();
        if (!before.equals(Current.NONE) || TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Identity lookup must run on its own, outside other work");
        }
        return run(new Current(Optional.empty(), Optional.empty(), Optional.of(identity)), before, work);
    }

    private static <T> T run(Current next, Current before, Supplier<T> work) {
        CURRENT.set(next);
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
