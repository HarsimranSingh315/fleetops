package ca.fleetops.platform.tenancy.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.platform.tenancy.application.MembershipGate.TenantAccessDenied;
import ca.fleetops.platform.tenancy.domain.TenantId;
import ca.fleetops.platform.tenancy.domain.UserId;
import ca.fleetops.testsupport.PostgresIntegrationTest;

/**
 * FND-09 (#13) acceptance: the tenant comes only from a verified membership (SEC-01) and is set per
 * transaction, so pooled connections never carry it into other work (SEC-02, CR-13).
 *
 * <p>The pool is cut to two connections so that every connection is reused by both tenants and by
 * work with no tenant, many times. Sign-in (FND-12) will call {@link MembershipGate} for each
 * request; until then the "requests" here are calls through the same gate. All data is synthetic.
 */
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=2")
class TenantContextTest extends PostgresIntegrationTest {

    @Autowired
    MembershipGate gate;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TransactionTemplate transactions;

    private TenantId orgA;
    private TenantId orgB;
    private UserId memberA;
    private UserId memberB;

    @BeforeEach
    void twoSyntheticCarriers() {
        orgA = createOrganization();
        orgB = createOrganization();
        memberA = createUser();
        memberB = createUser();
        addMember(orgA, memberA);
        addMember(orgA, createUser());
        addMember(orgA, createUser());   // A has 3 memberships
        addMember(orgB, memberB);        // B has 1, so a leak shows up as a wrong count
    }

    @Test
    void SEC02_poolDoesNotLeakTenant() throws Exception {
        Queue<String> problems = new ConcurrentLinkedQueue<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(16)) {
            List<Future<?>> done = new java.util.ArrayList<>();
            for (int i = 0; i < 1_000; i++) {
                int n = i;
                done.add(pool.submit(() -> {
                    try {
                        switch (n % 3) {
                            case 0 -> gate.asMember(memberA, orgA, () -> expectTenant(orgA, 3, n, problems));
                            case 1 -> gate.asMember(memberB, orgB, () -> expectTenant(orgB, 1, n, problems));
                            default -> expectNoTenant(n, problems);
                        }
                    } catch (RollbackOnPurpose expected) {
                        // Every 10th unit of work fails after reading; the next user of the connection
                        // must still see only its own tenant.
                    }
                }));
            }
            for (Future<?> f : done) {
                f.get();
            }
        }
        assertThat(problems).as("leaks across 1,000 interleaved units of work on 2 connections").isEmpty();
    }

    @Test
    void SEC02_queryOutsideATransactionAfterTenantWorkSeesNothing() {
        gate.asMember(memberA, orgA, () -> expectTenant(orgA, 3, 1, new ConcurrentLinkedQueue<>())); // 1: not a rollback unit
        for (int i = 0; i < 10; i++) {   // both pooled connections, in auto-commit mode
            assertThat(jdbc.queryForObject("SELECT count(*) FROM fleetops.organization", Long.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM fleetops.membership", Long.class)).isZero();
        }
    }

    @Test
    void SEC01_personWhoIsNotAMemberIsRefused() {
        AtomicBoolean ran = new AtomicBoolean();
        assertThrows(TenantAccessDenied.class, () -> gate.asMember(memberB, orgA, () -> ran.getAndSet(true)));
        assertThat(ran).isFalse();
    }

    @Test
    void SEC01_removedMemberIsRefused() {
        TenantContext.callAs(orgA, null, () -> transactions.execute(s -> jdbc.update(
                "UPDATE fleetops.membership SET status = 'removed' WHERE user_id = ?", memberA.value())));
        assertThrows(TenantAccessDenied.class, () -> gate.asMember(memberA, orgA, () -> "never"));
    }

    @Test
    void SEC01_unknownOrganizationIsRefusedLikeANonMember() {
        TenantAccessDenied unknown = assertThrows(TenantAccessDenied.class,
                () -> gate.asMember(memberA, new TenantId(UUID.randomUUID()), () -> "never"));
        TenantAccessDenied notMember = assertThrows(TenantAccessDenied.class,
                () -> gate.asMember(memberA, orgB, () -> "never"));
        assertThat(unknown.getMessage()).isEqualTo(notMember.getMessage());
    }

    @Test
    void SEC02_tenantMustBeSetBeforeTheTransactionStarts() {
        assertThrows(IllegalStateException.class, () -> transactions.execute(s ->
                gate.asMember(memberA, orgA, () -> "too late")));
    }

    @Test
    void SEC02_workForOneTenantCannotSwitchToAnother() {
        assertThrows(IllegalStateException.class, () -> gate.asMember(memberA, orgA, () ->
                gate.asMember(memberB, orgB, () -> "switched")));
        assertThat(TenantContext.current()).isEqualTo(TenantContext.Current.NONE);
    }

    @Test
    void SEC02_personWithNoOrganizationSeesOnlyTheirOwnAccount() {
        List<UUID> visible = gate.asPerson(memberA, () -> transactions.execute(s ->
                jdbc.queryForList("SELECT id FROM fleetops.user_account", UUID.class)));
        assertThat(visible).containsExactly(memberA.value());
    }

    @Test
    void SEC02_contextIsClearedAfterWorkEndsOrFails() {
        gate.asMember(memberA, orgA, () -> "ok");
        assertThat(TenantContext.current()).isEqualTo(TenantContext.Current.NONE);
        assertThrows(TenantAccessDenied.class, () -> gate.asMember(memberB, orgA, () -> "never"));
        assertThat(TenantContext.current()).isEqualTo(TenantContext.Current.NONE);
    }

    // ---- helpers ------------------------------------------------------------------------------

    private Object expectTenant(TenantId org, long memberships, int n, Queue<String> problems) {
        return transactions.execute(status -> {
            List<UUID> orgs = jdbc.queryForList("SELECT id FROM fleetops.organization", UUID.class);
            Long count = jdbc.queryForObject("SELECT count(*) FROM fleetops.membership", Long.class);
            if (!orgs.equals(List.of(org.value())) || count == null || count != memberships) {
                problems.add("unit " + n + " for " + org + " saw orgs=" + orgs + " memberships=" + count);
            }
            if (n % 10 == 0) {
                throw new RollbackOnPurpose();
            }
            return null;
        });
    }

    private void expectNoTenant(int n, Queue<String> problems) {
        transactions.execute(status -> {
            Long orgs = jdbc.queryForObject("SELECT count(*) FROM fleetops.organization", Long.class);
            Long memberships = jdbc.queryForObject("SELECT count(*) FROM fleetops.membership", Long.class);
            if (orgs == null || orgs != 0 || memberships == null || memberships != 0) {
                problems.add("unit " + n + " with no tenant saw orgs=" + orgs + " memberships=" + memberships);
            }
            return null;
        });
    }

    private TenantId createOrganization() {
        TenantId id = new TenantId(UUID.randomUUID());
        TenantContext.callAs(id, null, () -> transactions.execute(s -> jdbc.update(
                "INSERT INTO fleetops.organization (id, slug, name) VALUES (?, ?, 'Synthetic Carrier')",
                id.value(), "carrier-" + id.value().toString().substring(0, 8))));
        return id;
    }

    private UserId createUser() {
        UserId id = new UserId(UUID.randomUUID());
        gate.asPerson(id, () -> transactions.execute(s -> jdbc.update(
                "INSERT INTO fleetops.user_account (id, email, display_name) VALUES (?, ?, 'Synthetic Person')",
                id.value(), id.value() + "@example.test")));
        return id;
    }

    private void addMember(TenantId org, UserId user) {
        TenantContext.callAs(org, null, () -> transactions.execute(s -> jdbc.update(
                "INSERT INTO fleetops.membership (organization_id, user_id) VALUES (?, ?)",
                org.value(), user.value())));
    }

    private static final class RollbackOnPurpose extends RuntimeException {
    }
}
