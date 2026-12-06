package ca.fleetops.platform.tenancy.infrastructure;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;

import ca.fleetops.platform.tenancy.application.RequestId;
import ca.fleetops.platform.tenancy.application.TenantAccessDenied;
import ca.fleetops.platform.tenancy.application.TenantContext;

/**
 * Starts every database transaction with the current tenant, person and identity set for that
 * transaction only (SEC-02, CR-13, FND-09): {@code set_config(..., true)} is PostgreSQL's
 * {@code SET LOCAL}, so values end with the transaction and a pooled connection never carries them on.
 * Values are written on <em>every</em> transaction, empty when absent.
 *
 * <p>When both an organization and a person are set, the transaction then re-checks, inside itself,
 * that the account is active, the membership is active and the organization isn't closed, and takes a
 * share lock on the membership row (CR-28). A revocation committed before this transaction is seen; one
 * attempted during it waits until it ends. Spring wraps the resulting {@link TenantAccessDenied} in a
 * {@code CannotCreateTransactionException}; callers unwrap it with
 * {@link TenantAccessDenied#rethrowIfCause(Throwable)}.
 */
public class TenantAwareTransactionManager extends JdbcTransactionManager {

    private static final String SET_CONTEXT = "SELECT set_config('app.org_id', ?, true), "
            + "set_config('app.user_id', ?, true), set_config('app.idp_issuer', ?, true), "
            + "set_config('app.idp_subject', ?, true), set_config('app.request_id', ?, true)";

    private static final String RECHECK_MEMBERSHIP = "SELECT 1 FROM fleetops.membership m "
            + "JOIN fleetops.organization o ON o.id = m.organization_id "
            + "JOIN fleetops.user_account u ON u.id = m.user_id "
            + "WHERE m.user_id = ? AND m.organization_id = ? "
            + "AND m.status = 'active' AND o.status <> 'closed' AND u.status = 'active' "
            // FND-14: the organization row too, so a suspension or closure waits for this transaction and
            // every later transaction sees the new status (PLT-05).
            + "FOR SHARE OF m, o";

    public TenantAwareTransactionManager(DataSource dataSource) {
        super(dataSource);
    }

    @Override
    protected void prepareTransactionalConnection(Connection connection, TransactionDefinition definition)
            throws SQLException {
        super.prepareTransactionalConnection(connection, definition);
        TenantContext.Current current = TenantContext.current();
        try (PreparedStatement statement = connection.prepareStatement(SET_CONTEXT)) {
            statement.setString(1, current.organization().map(Object::toString).orElse(""));
            statement.setString(2, current.user().map(Object::toString).orElse(""));
            statement.setString(3, current.identity().map(i -> i.issuer()).orElse(""));
            statement.setString(4, current.identity().map(i -> i.subject()).orElse(""));
            statement.setString(5, RequestId.currentOrEmpty());
            statement.execute();
        }
        if (current.organization().isPresent() && current.user().isPresent()) {
            try (PreparedStatement check = connection.prepareStatement(RECHECK_MEMBERSHIP)) {
                check.setObject(1, current.user().get().value());
                check.setObject(2, current.organization().get().value());
                try (ResultSet rs = check.executeQuery()) {
                    if (!rs.next()) {
                        throw new TenantAccessDenied();
                    }
                }
            }
        }
    }
}
