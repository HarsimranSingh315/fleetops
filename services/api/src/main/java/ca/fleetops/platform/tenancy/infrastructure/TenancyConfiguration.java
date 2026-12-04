package ca.fleetops.platform.tenancy.infrastructure;

import javax.sql.DataSource;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Replaces Spring Boot's default transaction manager with the tenant-aware one, so every
 * {@code @Transactional} method and {@link TransactionTemplate} sets the tenant (FND-09).
 */
@Configuration(proxyBeanMethods = false)
public class TenancyConfiguration {

    @Bean
    JdbcTransactionManager transactionManager(DataSource dataSource) {
        return new TenantAwareTransactionManager(dataSource);
    }

    @Bean
    TransactionTemplate transactionTemplate(JdbcTransactionManager transactionManager) {
        return new TransactionTemplate(transactionManager);
    }
}
