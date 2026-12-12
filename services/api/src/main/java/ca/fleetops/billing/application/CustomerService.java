package ca.fleetops.billing.application;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import ca.fleetops.billing.domain.CustomerProfile;
import ca.fleetops.dispatch.application.LoadBoard;
import ca.fleetops.platform.authorization.CurrentPermissions;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.platform.tenancy.application.TenantContext;

/**
 * Customer billing profiles and which customer pays for an order (WF-04 A2, #113). Profiles may be incomplete;
 * readiness (#115) says what's missing. Every save keeps an insert-only revision (database trigger), so the
 * terms an invoice used can always be found again (WF-04 C). Orders are read only through the dispatch
 * module's public lookup; the association lives in this module's own table.
 */
@Service
public class CustomerService {

    public static final int MAX_SIZE = 200;

    /** A profile as the API shows it. {@code version} is what an update must send back. */
    public record CustomerView(UUID customerId, String legalName, String operatingName, String reference, String customerType,
            String billingEmail, String apContactName, String apContactPhone, String addressLine1, String addressLine2, String city,
            String region, String postalCode, String country, String billingCurrency, Integer paymentTermsDays,
            List<String> requiredDocuments, String billingInstructions, String status, int version, Instant createdAt,
            Instant updatedAt) {
    }

    public record Page(int page, int size, int total, List<CustomerView> items) {
    }

    /** A possible duplicate found before saving: which customer, and why it looks the same. */
    public record Match(UUID customerId, String legalName, String reason) {
    }

    /** Which customer pays for an order; {@code customer} is null when none is set. */
    public record OrderCustomer(UUID orderId, CustomerView customer) {
    }

    /** Possible duplicates: saving needs {@code confirmDuplicate}. */
    public static class PossibleDuplicate extends RuntimeException {
        private final List<Match> matches;

        public PossibleDuplicate(List<Match> matches) {
            super("Possible duplicate customer");
            this.matches = List.copyOf(matches);
        }

        public List<Match> matches() {
            return matches;
        }
    }

    /** The profile changed since the form was opened. */
    public static class StaleVersion extends RuntimeException {
        private final int currentVersion;

        public StaleVersion(int currentVersion) {
            super("Stale customer version");
            this.currentVersion = currentVersion;
        }

        public int currentVersion() {
            return currentVersion;
        }
    }

    private static final String COLUMNS = """
            id, legal_name, operating_name, reference, customer_type, billing_email, ap_contact_name, ap_contact_phone,
            address_line1, address_line2, city, region, postal_code, country, billing_currency, payment_terms_days,
            required_documents, billing_instructions, status, version, created_at, updated_at""";

    private static final RowMapper<CustomerView> VIEW = (rs, n) -> view(rs);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final CurrentPermissions permissions;
    private final LoadBoard loads;
    private final OrderTermsService terms;

    public CustomerService(JdbcTemplate jdbc, TransactionTemplate transactions, CurrentPermissions permissions, LoadBoard loads,
            OrderTermsService terms) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.permissions = permissions;
        this.loads = loads;
        this.terms = terms;
    }

    /** Customers of the selected organization, by legal name then ID (stable for paging); {@code q} searches names and reference. */
    public Page list(String q, String status, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_SIZE) {
            throw new BillingProblem(BillingProblem.Kind.INVALID_PAGE);
        }
        if (status != null && !status.isBlank() && !status.equals("active") && !status.equals("inactive")) {
            throw new BillingProblem(BillingProblem.Kind.INVALID_PAGE);
        }
        return transactions.execute(tx -> {
            require(Permission.CUSTOMERS_VIEW);
            String pattern = q == null || q.isBlank() ? null : "%" + q.strip().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            String filter = " WHERE (?::text IS NULL OR legal_name ILIKE ? OR operating_name ILIKE ? OR reference ILIKE ?)"
                    + " AND (?::text IS NULL OR status = ?)";
            String state = status == null || status.isBlank() ? null : status;
            Object[] args = {pattern, pattern, pattern, pattern, state, state};
            Integer total = jdbc.queryForObject("SELECT count(*) FROM fleetops.customer" + filter, Integer.class, args);
            List<Object> pageArgs = new ArrayList<>(Arrays.asList(args));
            pageArgs.add((long) page * size);
            pageArgs.add(size);
            List<CustomerView> items = jdbc.query("SELECT " + COLUMNS + " FROM fleetops.customer" + filter
                    + " ORDER BY lower(legal_name), id OFFSET ? LIMIT ?", VIEW, pageArgs.toArray());
            return new Page(page, size, total == null ? 0 : total, items);
        });
    }

    public CustomerView get(UUID id) {
        return transactions.execute(tx -> {
            require(Permission.CUSTOMERS_VIEW);
            return find(id, false);
        });
    }

    /** Checked inside the idempotent command's transaction. */
    public void requireMayManage() {
        require(Permission.CUSTOMERS_MANAGE);
    }

    public void requireMaySetOrderCustomer() {
        require(Permission.ORDERS_CUSTOMER);
    }

    /** Creates a profile. A possible duplicate is refused unless {@code confirmDuplicate} is true. */
    public CustomerView create(CustomerProfile profile, boolean confirmDuplicate) {
        return transactions.execute(tx -> {
            requireMayManage();
            UUID membership = membership();
            if (!confirmDuplicate) {
                refuseDuplicates(profile, null);
            }
            UUID id = UUID.randomUUID();
            try {
                jdbc.update("""
                        INSERT INTO fleetops.customer (id, organization_id, legal_name, operating_name, reference, customer_type, billing_email,
                            ap_contact_name, ap_contact_phone, address_line1, address_line2, city, region, postal_code, country,
                            billing_currency, payment_terms_days, required_documents, billing_instructions, status,
                            created_by_membership, updated_by_membership)
                        VALUES (?, fleetops.current_org_id(), ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::text[], ?, ?, ?, ?)""",
                        id, profile.legalName(), profile.operatingName(), profile.reference(), profile.customerType(), profile.billingEmail(),
                        profile.apContactName(), profile.apContactPhone(), profile.addressLine1(), profile.addressLine2(), profile.city(),
                        profile.region(), profile.postalCode(), profile.country(), profile.billingCurrency(), profile.paymentTermsDays(),
                        arrayLiteral(profile.requiredDocuments()), profile.billingInstructions(), profile.status(), membership, membership);
            } catch (DuplicateKeyException e) {
                throw new BillingProblem(BillingProblem.Kind.REFERENCE_TAKEN);
            }
            return find(id, false);
        });
    }

    /** Replaces a profile if it's still at {@code expectedVersion}; otherwise refuses with the current version. */
    public CustomerView update(UUID id, CustomerProfile profile, int expectedVersion, boolean confirmDuplicate) {
        return transactions.execute(tx -> {
            requireMayManage();
            UUID membership = membership();
            CustomerView current = find(id, true);
            if (current.version() != expectedVersion) {
                throw new StaleVersion(current.version());
            }
            if (!confirmDuplicate) {
                refuseDuplicates(profile, id);
            }
            try {
                jdbc.update("""
                        UPDATE fleetops.customer SET legal_name = ?, operating_name = ?, reference = ?, customer_type = ?, billing_email = ?,
                            ap_contact_name = ?, ap_contact_phone = ?, address_line1 = ?, address_line2 = ?, city = ?, region = ?,
                            postal_code = ?, country = ?, billing_currency = ?, payment_terms_days = ?, required_documents = ?::text[],
                            billing_instructions = ?, status = ?, updated_by_membership = ?, updated_at = now(), version = version + 1
                        WHERE id = ?""",
                        profile.legalName(), profile.operatingName(), profile.reference(), profile.customerType(), profile.billingEmail(),
                        profile.apContactName(), profile.apContactPhone(), profile.addressLine1(), profile.addressLine2(), profile.city(),
                        profile.region(), profile.postalCode(), profile.country(), profile.billingCurrency(), profile.paymentTermsDays(),
                        arrayLiteral(profile.requiredDocuments()), profile.billingInstructions(), profile.status(), membership, id);
            } catch (DuplicateKeyException e) {
                throw new BillingProblem(BillingProblem.Kind.REFERENCE_TAKEN);
            }
            return find(id, false);
        });
    }

    /**
     * Sets which customer pays for an order (WF-04 A2, A2.1). The first time, the order's commercial terms version 1
     * is captured from the customer's current profile. Choosing the same customer again changes nothing. Changing to
     * another customer is an audited amendment (ADR-0024): it needs {@code orders.terms} and the order's current terms
     * version ({@code expectedTermsVersion}, 0 when it has none), and records a new terms version.
     * Only an active customer can be chosen.
     */
    public OrderCustomer setOrderCustomer(UUID orderId, UUID customerId, Integer expectedTermsVersion) {
        return transactions.execute(tx -> {
            requireMaySetOrderCustomer();
            UUID membership = membership();
            if (!loads.orderExists(orderId)) {
                throw new BillingProblem(BillingProblem.Kind.NOT_FOUND);
            }
            CustomerView customer = find(customerId, false, BillingProblem.Kind.CUSTOMER_NOT_FOUND);
            if (!"active".equals(customer.status())) {
                throw new BillingProblem(BillingProblem.Kind.CUSTOMER_INACTIVE);
            }
            List<UUID> existing = jdbc.queryForList("SELECT customer_id FROM fleetops.order_customer WHERE order_id = ? FOR UPDATE",
                    UUID.class, orderId);
            if (existing.isEmpty()) {
                try {
                    jdbc.update("INSERT INTO fleetops.order_customer (organization_id, order_id, customer_id, set_by_membership) "
                            + "VALUES (fleetops.current_org_id(), ?, ?, ?)", orderId, customerId, membership);
                } catch (DuplicateKeyException e) {
                    // Someone set it at the same moment: the caller sees the order's state and can try again knowingly.
                    throw new StaleVersion(terms.currentVersion(orderId));
                }
                terms.captureInitial(orderId, customerId, membership);
            } else if (!existing.get(0).equals(customerId)) {
                if (!terms.mayAmend() || expectedTermsVersion == null) {
                    throw new BillingProblem(terms.mayAmend() ? BillingProblem.Kind.TERMS_AMENDMENT_REQUIRED : BillingProblem.Kind.NOT_ALLOWED);
                }
                jdbc.update("UPDATE fleetops.order_customer SET customer_id = ?, set_by_membership = ?, set_at = now(), version = version + 1 "
                        + "WHERE order_id = ?", customerId, membership, orderId);
                terms.captureCustomerChange(orderId, customerId, expectedTermsVersion, membership);
            }
            return new OrderCustomer(orderId, customer);
        });
    }

    public OrderCustomer orderCustomer(UUID orderId) {
        return transactions.execute(tx -> {
            require(Permission.CUSTOMERS_VIEW);
            if (!loads.orderExists(orderId)) {
                throw new BillingProblem(BillingProblem.Kind.NOT_FOUND);
            }
            return new OrderCustomer(orderId, customerOfOrder(orderId));
        });
    }

    /** For readiness (#115), inside its transaction: the current profile of the customer paying for an order, or null. */
    public CustomerView customerOfOrder(UUID orderId) {
        List<CustomerView> found = jdbc.query("SELECT " + prefixed("c") + " FROM fleetops.order_customer oc "
                + "JOIN fleetops.customer c ON c.organization_id = oc.organization_id AND c.id = oc.customer_id WHERE oc.order_id = ?",
                VIEW, orderId);
        return found.isEmpty() ? null : found.get(0);
    }

    /** For readiness (#115), inside its transaction: the current customer of each of these orders that has one. */
    public java.util.Map<UUID, CustomerView> customersOfOrders(java.util.Collection<UUID> orderIds) {
        java.util.Map<UUID, CustomerView> found = new java.util.HashMap<>();
        if (orderIds.isEmpty()) {
            return found;
        }
        String ids = "{" + String.join(",", orderIds.stream().map(UUID::toString).toList()) + "}";
        jdbc.query("SELECT oc.order_id, " + prefixed("c") + " FROM fleetops.order_customer oc "
                + "JOIN fleetops.customer c ON c.organization_id = oc.organization_id AND c.id = oc.customer_id "
                + "WHERE oc.order_id = ANY (?::uuid[])",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> found.put(rs.getObject(1, UUID.class), view(rs, 1)), ids);
        return found;
    }

    private void refuseDuplicates(CustomerProfile profile, UUID self) {
        List<Match> matches = new ArrayList<>(jdbc.query("""
                SELECT id, legal_name, CASE WHEN name_key = fleetops.customer_name_key(?) THEN 'similar-name' ELSE 'same-billing-email' END
                FROM fleetops.customer
                WHERE (?::uuid IS NULL OR id <> ?::uuid)
                  AND (name_key = fleetops.customer_name_key(?) OR (?::text IS NOT NULL AND lower(billing_email) = lower(?)))
                ORDER BY lower(legal_name), id LIMIT 10""",
                (rs, n) -> new Match(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)),
                profile.legalName(), self == null ? null : self.toString(), self == null ? null : self.toString(), profile.legalName(),
                profile.billingEmail(), profile.billingEmail()));
        if (!matches.isEmpty()) {
            throw new PossibleDuplicate(matches);
        }
    }

    private CustomerView find(UUID id, boolean lock) {
        return find(id, lock, BillingProblem.Kind.NOT_FOUND);
    }

    private CustomerView find(UUID id, boolean lock, BillingProblem.Kind missing) {
        List<CustomerView> found = jdbc.query("SELECT " + COLUMNS + " FROM fleetops.customer WHERE id = ?" + (lock ? " FOR UPDATE" : ""),
                VIEW, id);
        if (found.isEmpty()) {
            throw new BillingProblem(missing);
        }
        return found.get(0);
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

    private static String prefixed(String alias) {
        return Arrays.stream(COLUMNS.split(",")).map(c -> alias + "." + c.strip()).reduce((a, b) -> a + ", " + b).orElseThrow();
    }

    /** A PostgreSQL text[] literal from fixed codes (already checked against the allowed list). */
    private static String arrayLiteral(List<String> codes) {
        return "{" + String.join(",", codes) + "}";
    }

    private static CustomerView view(ResultSet rs) throws SQLException {
        return view(rs, 0);
    }

    /** The view from the columns after the first {@code skip} ones. */
    private static CustomerView view(ResultSet rs, int skip) throws SQLException {
        int k = skip;
        Array docs = rs.getArray(k + 17);
        List<String> documents = docs == null ? List.of() : List.of((String[]) docs.getArray());
        Object terms = rs.getObject(k + 16);
        return new CustomerView(rs.getObject(k + 1, UUID.class), rs.getString(k + 2), rs.getString(k + 3), rs.getString(k + 4),
                rs.getString(k + 5), rs.getString(k + 6), rs.getString(k + 7), rs.getString(k + 8), rs.getString(k + 9),
                rs.getString(k + 10), rs.getString(k + 11), rs.getString(k + 12), rs.getString(k + 13), rs.getString(k + 14),
                rs.getString(k + 15), terms == null ? null : ((Number) terms).intValue(), documents, rs.getString(k + 18),
                rs.getString(k + 19), rs.getInt(k + 20), rs.getTimestamp(k + 21).toInstant(), rs.getTimestamp(k + 22).toInstant());
    }
}
