package ca.fleetops.platform.tenancy.application;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.platform.tenancy.domain.ExternalIdentity;
import ca.fleetops.platform.tenancy.domain.UserId;

/**
 * Finds the FleetOps user behind a validated identity (issuer + subject, ADR-0005). The lookup runs with
 * only that identity set, so row-level security shows only its own mapping row; accounts are never found
 * by email.
 */
@Service
public class IdentityResolver {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public IdentityResolver(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    /** The user if the identity is linked to an <em>active</em> account; empty for unknown or disabled. */
    public Optional<UserId> activeUser(ExternalIdentity identity) {
        List<UUID> found = TenantContext.callAsIdentity(identity, () -> transactions.execute(status -> jdbc.queryForList(
                "SELECT u.id FROM fleetops.external_identity e "
                        + "JOIN fleetops.user_account u ON u.id = e.user_id WHERE u.status = 'active'",
                UUID.class)));
        return found == null || found.size() != 1 ? Optional.empty() : Optional.of(new UserId(found.get(0)));
    }
}
