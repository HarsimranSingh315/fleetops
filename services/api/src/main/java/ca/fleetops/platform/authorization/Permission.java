package ca.fleetops.platform.authorization;

/**
 * What a member may do (ID-4, SEC-07). Each business module adds its own permissions here in its own pull
 * request, with the roles that hold them in {@link RolePermissions} and in
 * {@code docs/engineering/permission-matrix.md}.
 */
public enum Permission {
    PROFILE_READ("profile.read"),
    INVITATIONS_MANAGE("invitations.manage"),
    MEMBERS_MANAGE("members.manage"),
    MEMBERSHIP_LEAVE("membership.leave"),
    /** WF-01 (#81, ADR-0009): create an order with its load and stops. */
    ORDERS_CREATE("orders.create"),
    /** WF-01 (#81, ADR-0009): see orders, loads and the dispatch board. */
    LOADS_VIEW("loads.view"),
    /** WF-02 (#87, ADR-0019): assign a driver and a truck to a planned load. */
    LOADS_ASSIGN("loads.assign"),
    /** WF-03 (#91): dispatch a load and record its stop events (arrived, departed) from the office. */
    LOADS_DISPATCH("loads.dispatch"),
    /** WF-04 A1 (#103): see billing readiness, read-only (founder, 12 Dec 2026). */
    BILLING_READ("billing.read"),
    /** WF-04 A2 (#113): see customer billing profiles. */
    CUSTOMERS_VIEW("customers.view"),
    /** WF-04 A2 (#113): create and change customer billing profiles. */
    CUSTOMERS_MANAGE("customers.manage"),
    /** WF-04 A2 (#113): set which customer pays for an order. */
    ORDERS_CUSTOMER("orders.customer"),
    /** WF-04 A2.1 (#120): amend an order's commercial terms, or review an older order's (founder: owner, accounting). */
    ORDERS_TERMS("orders.terms"),
    /** WF-04 A3a (#122): see a load's charges and propose or change proposed ones. */
    CHARGES_PROPOSE("charges.propose"),
    /** WF-04 A3a (#122): approve, reject or void charges (never one's own, except the audited sole-approver exception). */
    CHARGES_APPROVE("charges.approve"),
    /** WF-04 A3a (#122): turn the sole-approver exception on or off (owner only, founder 12 Dec 2026). */
    BILLING_POLICY("billing.policy");

    private final String key;

    Permission(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }
}
