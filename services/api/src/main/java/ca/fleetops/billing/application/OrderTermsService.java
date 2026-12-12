package ca.fleetops.billing.application;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.dispatch.application.LoadBoard;
import ca.fleetops.platform.authorization.CurrentPermissions;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.platform.tenancy.application.TenantContext;

/**
 * Commercial terms fixed per order, in insert-only versions (WF-04 A2.1, #120, ADR-0024, CR-32). Every version is
 * copied by the database from one customer revision, so the values can't drift from the profile version they came
 * from. A later profile change never changes an existing order: it is shown as a difference, and someone with
 * {@code orders.terms} decides whether to apply it, with a reason. Orders that got a customer before terms existed
 * have no version until someone reviews them; no history is invented.
 */
@Service
public class OrderTermsService {

    /** Reasons a person may give for a new version of an order's terms. */
    public static final Set<String> AMENDMENT_REASONS = Set.of("customer_profile_updated", "entry_error", "other");

    /** One version of an order's terms. {@code customerProfileVersion} is the profile version it was copied from. */
    public record TermsVersion(int version, UUID customerId, String customerName, UUID customerRevisionId, int customerProfileVersion,
            String billingCurrency, Integer paymentTermsDays, List<String> requiredDocuments, String reason, String explanation,
            Instant createdAt) {
    }

    /** One field where the customer's current profile differs from the order's current terms. */
    public record Difference(String field, Object orderTerms, Object customerProfile) {
    }

    /**
     * An order's terms: {@code current} is the highest version (null when none); {@code reviewRequired} is true when
     * the order has a customer but no terms; {@code profileDifferences} lists what the customer's current profile would
     * change (never applied by itself).
     */
    public record OrderTerms(UUID orderId, UUID customerId, boolean reviewRequired, TermsVersion current, List<TermsVersion> versions,
            int currentCustomerProfileVersion, List<Difference> profileDifferences) {
    }

    /** What readiness needs per order, read inside its transaction. */
    public record Facts(TermsVersion current, boolean reviewRequired, List<String> differingFields) {
    }

    private static final String VERSION_COLUMNS = """
            t.version, t.customer_id, c.legal_name, t.customer_revision_id, r.version, t.billing_currency, t.payment_terms_days,
            t.required_documents, t.reason_code, t.reason_text, t.created_at
            """;

    private static final String VERSION_FROM = """
             FROM fleetops.order_commercial_terms t
             JOIN fleetops.customer c ON c.organization_id = t.organization_id AND c.id = t.customer_id
             JOIN fleetops.customer_revision r ON r.organization_id = t.organization_id AND r.id = t.customer_revision_id""";

    private static final RowMapper<TermsVersion> VERSION = (rs, n) -> version(rs, 0);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final CurrentPermissions permissions;
    private final LoadBoard loads;

    public OrderTermsService(JdbcTemplate jdbc, TransactionTemplate transactions, CurrentPermissions permissions, LoadBoard loads) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.permissions = permissions;
        this.loads = loads;
    }

    public void requireMayAmend() {
        require(Permission.ORDERS_TERMS);
    }

    public boolean mayAmend() {
        return permissions.allow(Permission.ORDERS_TERMS);
    }

    public OrderTerms get(UUID orderId) {
        return transactions.execute(tx -> {
            require(Permission.CUSTOMERS_VIEW);
            if (!loads.orderExists(orderId)) {
                throw new BillingProblem(BillingProblem.Kind.NOT_FOUND);
            }
            return terms(orderId);
        });
    }

    /**
     * Appends a version copied from the customer's current profile. With no version yet the reason must be
     * {@code reviewed_existing_order} and {@code expectedVersion} 0; otherwise one of {@link #AMENDMENT_REASONS},
     * and {@code expectedVersion} the current version. Refused when nothing would change.
     */
    public OrderTerms amend(UUID orderId, String reason, String explanation, int expectedVersion) {
        return transactions.execute(tx -> {
            requireMayAmend();
            UUID membership = membership();
            if (!loads.orderExists(orderId)) {
                throw new BillingProblem(BillingProblem.Kind.NOT_FOUND);
            }
            UUID customer = lockOrderCustomer(orderId);
            if (customer == null) {
                throw new BillingProblem(BillingProblem.Kind.BILLING_CUSTOMER_MISSING);
            }
            int current = currentVersion(orderId);
            if (current != expectedVersion) {
                throw new CustomerService.StaleVersion(current);
            }
            String text = explanation == null || explanation.isBlank() ? null : explanation.strip();
            boolean first = current == 0;
            if (first ? !"reviewed_existing_order".equals(reason) : !AMENDMENT_REASONS.contains(reason)) {
                throw new BillingProblem(BillingProblem.Kind.INVALID_TERMS_REASON);
            }
            if ("other".equals(reason) != (text != null) || (text != null && (text.length() > 200 || text.matches(".*\\p{Cntrl}.*")))) {
                throw new BillingProblem(BillingProblem.Kind.INVALID_TERMS_REASON);
            }
            if (!first && differences(orderId, customer).isEmpty()) {
                throw new BillingProblem(BillingProblem.Kind.TERMS_UNCHANGED);
            }
            insert(orderId, customer, current + 1, reason, text, membership);
            return terms(orderId);
        });
    }

    /** Inside the caller's transaction: version 1 when a billing customer is first set on an order. */
    void captureInitial(UUID orderId, UUID customerId, UUID membership) {
        insert(orderId, customerId, 1, "initial_capture", null, membership);
    }

    /**
     * Inside the caller's transaction, with the order's customer row locked: a new version for a changed billing
     * customer (an audited amendment). {@code expectedVersion} must be the current version (0 when none).
     */
    void captureCustomerChange(UUID orderId, UUID customerId, int expectedVersion, UUID membership) {
        int current = currentVersion(orderId);
        if (current != expectedVersion) {
            throw new CustomerService.StaleVersion(current);
        }
        insert(orderId, customerId, current + 1, "customer_changed", null, membership);
    }

    /** For readiness, inside its transaction: the terms facts of each order that has a customer. */
    public Map<UUID, Facts> factsOfOrders(Collection<UUID> orderIds) {
        Map<UUID, Facts> found = new HashMap<>();
        if (orderIds.isEmpty()) {
            return found;
        }
        String ids = "{" + String.join(",", orderIds.stream().map(UUID::toString).toList()) + "}";
        Map<UUID, UUID> customers = new HashMap<>();
        jdbc.query("SELECT order_id, customer_id FROM fleetops.order_customer WHERE order_id = ANY (?::uuid[])",
                (RowCallbackHandler) rs -> customers.put(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)), ids);
        Map<UUID, TermsVersion> latest = new HashMap<>();
        jdbc.query("SELECT DISTINCT ON (t.order_id) t.order_id, " + VERSION_COLUMNS + VERSION_FROM
                + " WHERE t.order_id = ANY (?::uuid[]) ORDER BY t.order_id, t.version DESC",
                (RowCallbackHandler) rs -> latest.put(rs.getObject(1, UUID.class), version(rs, 1)), ids);
        for (Map.Entry<UUID, UUID> e : customers.entrySet()) {
            TermsVersion current = latest.get(e.getKey());
            List<String> fields = current == null ? List.of()
                    : compare(current, profile(e.getValue())).stream().map(Difference::field).toList();
            found.put(e.getKey(), new Facts(current, current == null, fields));
        }
        return found;
    }

    // ---- internals -------------------------------------------------------------------------------

    private OrderTerms terms(UUID orderId) {
        List<UUID> customer = jdbc.queryForList("SELECT customer_id FROM fleetops.order_customer WHERE order_id = ?", UUID.class, orderId);
        List<TermsVersion> versions = jdbc.query("SELECT " + VERSION_COLUMNS + VERSION_FROM + " WHERE t.order_id = ? ORDER BY t.version",
                VERSION, orderId);
        if (customer.isEmpty()) {
            return new OrderTerms(orderId, null, false, null, versions, 0, List.of());
        }
        TermsVersion current = versions.isEmpty() ? null : versions.get(versions.size() - 1);
        Profile profile = profile(customer.get(0));
        return new OrderTerms(orderId, customer.get(0), current == null, current, versions, profile.version(),
                current == null ? List.of() : compare(current, profile));
    }

    private List<Difference> differences(UUID orderId, UUID customer) {
        List<TermsVersion> latest = jdbc.query("SELECT " + VERSION_COLUMNS + VERSION_FROM
                + " WHERE t.order_id = ? ORDER BY t.version DESC LIMIT 1", VERSION, orderId);
        return latest.isEmpty() ? List.of() : compare(latest.get(0), profile(customer));
    }

    private record Profile(UUID customerId, int version, String billingCurrency, Integer paymentTermsDays, List<String> requiredDocuments) {
    }

    private Profile profile(UUID customer) {
        return jdbc.queryForObject("SELECT id, version, billing_currency, payment_terms_days, required_documents FROM fleetops.customer WHERE id = ?",
                (rs, n) -> new Profile(rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3), integer(rs, 4), documents(rs, 5)), customer);
    }

    /** What would change if the customer's current profile were applied to these terms. */
    private static List<Difference> compare(TermsVersion terms, Profile profile) {
        List<Difference> out = new ArrayList<>();
        if (!terms.customerId().equals(profile.customerId())) {
            out.add(new Difference("customer", terms.customerId(), profile.customerId()));
            return out;
        }
        if (!Objects.equals(terms.billingCurrency(), profile.billingCurrency())) {
            out.add(new Difference("billingCurrency", terms.billingCurrency(), profile.billingCurrency()));
        }
        if (!Objects.equals(terms.paymentTermsDays(), profile.paymentTermsDays())) {
            out.add(new Difference("paymentTermsDays", terms.paymentTermsDays(), profile.paymentTermsDays()));
        }
        if (!terms.requiredDocuments().equals(profile.requiredDocuments())) {
            out.add(new Difference("requiredDocuments", terms.requiredDocuments(), profile.requiredDocuments()));
        }
        return out;
    }

    private void insert(UUID orderId, UUID customerId, int version, String reason, String text, UUID membership) {
        try {
            // The values come from the customer's current revision (copied by the database trigger).
            int rows = jdbc.update("""
                    INSERT INTO fleetops.order_commercial_terms (organization_id, order_id, version, customer_id, customer_revision_id,
                        required_documents, reason_code, reason_text, created_by_membership)
                    SELECT c.organization_id, ?, ?, c.id, r.id, '{}', ?, ?, ?
                    FROM fleetops.customer c
                    JOIN fleetops.customer_revision r ON r.organization_id = c.organization_id AND r.customer_id = c.id AND r.version = c.version
                    WHERE c.id = ?""", orderId, version, reason, text, membership, customerId);
            if (rows != 1) {
                throw new BillingProblem(BillingProblem.Kind.CUSTOMER_NOT_FOUND);
            }
        } catch (DuplicateKeyException e) {
            throw new CustomerService.StaleVersion(currentVersion(orderId));
        }
    }

    private UUID lockOrderCustomer(UUID orderId) {
        List<UUID> found = jdbc.queryForList("SELECT customer_id FROM fleetops.order_customer WHERE order_id = ? FOR UPDATE", UUID.class, orderId);
        return found.isEmpty() ? null : found.get(0);
    }

    int currentVersion(UUID orderId) {
        Integer v = jdbc.queryForObject("SELECT coalesce(max(version), 0) FROM fleetops.order_commercial_terms WHERE order_id = ?",
                Integer.class, orderId);
        return v == null ? 0 : v;
    }

    private void require(Permission permission) {
        if (TenantContext.current().organization().isEmpty()) {
            throw new BillingProblem(BillingProblem.Kind.ORGANIZATION_REQUIRED);
        }
        if (!permissions.allow(permission)) {
            throw new BillingProblem(BillingProblem.Kind.NOT_ALLOWED);
        }
    }

    private UUID membership() {
        UUID user = TenantContext.current().user().orElseThrow(() -> new BillingProblem(BillingProblem.Kind.NOT_ALLOWED)).value();
        List<UUID> found = jdbc.queryForList("SELECT id FROM fleetops.membership WHERE user_id = ? AND status = 'active'", UUID.class, user);
        if (found.size() != 1) {
            throw new BillingProblem(BillingProblem.Kind.NOT_ALLOWED);
        }
        return found.get(0);
    }

    private static TermsVersion version(ResultSet rs, int skip) throws SQLException {
        int k = skip;
        return new TermsVersion(rs.getInt(k + 1), rs.getObject(k + 2, UUID.class), rs.getString(k + 3), rs.getObject(k + 4, UUID.class),
                rs.getInt(k + 5), rs.getString(k + 6), integer(rs, k + 7), documents(rs, k + 8), rs.getString(k + 9), rs.getString(k + 10),
                rs.getTimestamp(k + 11).toInstant());
    }

    private static Integer integer(ResultSet rs, int column) throws SQLException {
        Object value = rs.getObject(column);
        return value == null ? null : ((Number) value).intValue();
    }

    private static List<String> documents(ResultSet rs, int column) throws SQLException {
        Array docs = rs.getArray(column);
        return docs == null ? List.of() : List.of((String[]) docs.getArray());
    }
}
