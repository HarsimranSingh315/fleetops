package ca.fleetops.platform.tenancy.application;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.platform.tenancy.domain.TenantId;

/**
 * The rule every scheduled job that works for one organization must follow (FND-14, PLT-05): it runs only
 * while the organization is active. Suspended and closed organizations are skipped and the skip is logged
 * (organization id, job name, status; no personal data). There are no scheduled jobs yet: the worker
 * arrives later (ADR-011), and each tenant job then calls this. A job that still writes after a suspension
 * lands is refused by the database (V202612060900).
 */
@Component
public class TenantJobs {

    private static final Logger LOG = LoggerFactory.getLogger(TenantJobs.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public TenantJobs(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    /** Runs {@code job} if the organization is active; returns whether it ran. */
    public boolean runIfActive(TenantId organization, String jobName, Runnable job) {
        String status = transactions.execute(s -> {
            // A job has no signed-in person: look at exactly this organization under row-level security.
            jdbc.queryForObject("SELECT set_config('app.org_id', ?, true)", String.class, organization.value().toString());
            List<String> found = jdbc.queryForList("SELECT status FROM fleetops.organization WHERE id = ?", String.class,
                    organization.value());
            return found.isEmpty() ? "unknown" : found.get(0);
        });
        if (!"active".equals(status)) {
            LOG.info("Skipped job {} for organization {}: {}", jobName, organization.value(), status);
            return false;
        }
        job.run();
        return true;
    }
}
