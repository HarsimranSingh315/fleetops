package ca.fleetops.platform.tenancy.infrastructure;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;

import ca.fleetops.platform.tenancy.application.TenantContext;

/**
 * Starts every database transaction with the current tenant set for that transaction only
 * (SEC-02, CR-13, FND-09): {@code set_config('app.org_id', ..., true)} is PostgreSQL's
 * {@code SET LOCAL}, so the value ends with the transaction and a pooled connection never carries it
 * into the next one.
 *
 * <p>The value is written on <em>every</em> transaction, empty when there is no tenant, so nothing
 * left on a connection by earlier work can ever count as a tenant (row-level security treats empty as
 * "no tenant": no rows).
 */
public class TenantAwareTransactionManager extends JdbcTransactionManager {

    private static final String SET_TENANT =
            "SELECT set_config('app.org_id', ?, true), set_config('app.user_id', ?, true)";

    public TenantAwareTransactionManager(DataSource dataSource) {
        super(dataSource);
    }

    @Override
    protected void prepareTransactionalConnection(Connection connection, TransactionDefinition definition)
            throws SQLException {
        super.prepareTransactionalConnection(connection, definition);
        TenantContext.Current current = TenantContext.current();
        try (PreparedStatement statement = connection.prepareStatement(SET_TENANT)) {
            statement.setString(1, current.organization().map(Object::toString).orElse(""));
            statement.setString(2, current.user().map(Object::toString).orElse(""));
            statement.execute();
        }
    }
}
