package ca.fleetops.platform.tenancy.application;

import java.util.function.Supplier;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.platform.tenancy.domain.TenantId;
import ca.fleetops.platform.tenancy.domain.UserId;

/**
 * The only way application code gets a tenant (SEC-01): the signed-in person names the organization
 * they selected, and the gate lets the work run for it only if they have an <em>active</em>
 * membership there. Anything else is refused the same way as a missing organization, so the
 * caller can answer 404 and reveal nothing (ADR-013).
 *
 * <p>The membership check itself runs with row-level security for that organization, so it can only
 * ever see that organization's memberships.
 */
@Service
public class MembershipGate {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public MembershipGate(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    /** Runs {@code work} for {@code organization} if {@code user} is an active member; otherwise refuses. */
    public <T> T asMember(UserId user, TenantId organization, Supplier<T> work) {
        return TenantContext.callAs(organization, user, () -> {
            Boolean member = transactions.execute(status -> jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM fleetops.membership WHERE user_id = ? AND status = 'active')",
                    Boolean.class, user.value()));
            if (!Boolean.TRUE.equals(member)) {
                throw new TenantAccessDenied();
            }
            return work.get();
        });
    }

    /** Runs {@code work} for a person with no organization selected: they see only their own account. */
    public <T> T asPerson(UserId user, Supplier<T> work) {
        return TenantContext.callAs(null, user, work);
    }

    /** Refused: not a member, removed, or no such organization. Deliberately says nothing more. */
    public static final class TenantAccessDenied extends RuntimeException {
        TenantAccessDenied() {
            super("Not found");
        }
    }
}
