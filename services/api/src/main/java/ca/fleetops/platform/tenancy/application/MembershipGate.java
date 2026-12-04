package ca.fleetops.platform.tenancy.application;

import java.util.function.Supplier;

import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.platform.tenancy.domain.TenantId;
import ca.fleetops.platform.tenancy.domain.UserId;

/**
 * The only way application code gets a tenant (SEC-01, CR-28): the signed-in person names the
 * organization they selected, and the work runs for it only if their account is active, their
 * membership there is active and the organization isn't closed. Anything else is refused with
 * {@link TenantAccessDenied}, the same way for every reason, so the API can answer 404.
 *
 * <p>The check is the one every business transaction repeats (see {@code TenantAwareTransactionManager}):
 * starting a transaction for this organization and person verifies them, with row-level security
 * already limited to that organization.
 */
@Service
public class MembershipGate {

    private final TransactionTemplate transactions;

    public MembershipGate(TransactionTemplate transactions) {
        this.transactions = transactions;
    }

    /** Runs {@code work} for {@code organization} if {@code user} may access it; otherwise refuses. */
    public <T> T asMember(UserId user, TenantId organization, Supplier<T> work) {
        return TenantContext.callAs(organization, user, () -> {
            try {
                transactions.executeWithoutResult(status -> { });
            } catch (TransactionException e) {
                TenantAccessDenied.rethrowIfCause(e);
                throw e;
            }
            return work.get();
        });
    }

    /** Runs {@code work} for a person with no organization selected: own account and memberships only. */
    public <T> T asPerson(UserId user, Supplier<T> work) {
        return TenantContext.callAs(null, user, work);
    }
}
