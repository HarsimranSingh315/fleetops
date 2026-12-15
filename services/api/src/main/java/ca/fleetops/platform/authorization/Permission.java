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
    CHARGES_PROPOSE("charges.propose"),
    CHARGES_APPROVE("charges.approve"),
    /** WF-04 A3a (#122, #121): turn the sole-approver exception on or off (owner only, founder 12 Dec 2026). */
    BILLING_POLICY("billing.policy"),
    /** WF-04 A4 (#142, DSP-11): open, update, resolve and cancel problems and disputes on a load. */
    PROBLEMS_MANAGE("problems.manage"),
    /** WF-04 A4 (#142, FIN-02): release a problem's billing hold while it is still open, with a reason. */
    BILLING_HOLD_RELEASE("billing.hold_release"),
    /** A4.2 (#147): upload receipts (lumper, scale, other) for billing evidence, without dispatch permissions. */
    DOCUMENTS_UPLOAD_RECEIPTS("documents.upload_receipts"),
    /** #153: set or clear a load's default owner (owner, admin, manager, dispatcher; founder 12 Dec 2026). */
    WORK_LOAD_OWNER("work.load_owner"),
    /** #153: assign, reassign or unassign work to other people (owner, admin, manager). */
    WORK_ASSIGN("work.assign"),
    /** #153: claim unassigned work you can act on, or give back your own (every office role). Grants nothing else. */
    WORK_CLAIM("work.claim"),
    /**
     * ADR-0028 step 1 (founder, 14 Dec 2026): read a load's charges (amounts, totals, history). Split from
     * {@code charges.propose} with exactly the same roles, so nobody's access changed.
     */
    CHARGES_READ("charges.read"),
    /**
     * ADR-0028 step 1: read the files of financial documents (rate confirmations and receipts). Granted to exactly the
     * roles that hold {@code loads.view}, so nobody's access changed.
     */
    DOCUMENTS_FINANCIAL_READ("documents.financial.read");

    private final String key;

    Permission(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }
}
