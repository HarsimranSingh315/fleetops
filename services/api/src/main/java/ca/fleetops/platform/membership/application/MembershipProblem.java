package ca.fleetops.platform.membership.application;

/**
 * Why an invitation or membership change was refused (ID-3, PLT-04). Each kind has one fixed answer for the
 * person; none says more than needed (for example, every unusable invitation gets the same answer).
 */
public final class MembershipProblem extends RuntimeException {

    public enum Kind {
        /** The organization is suspended: read only, every change refused (PLT-05, FND-14). */
        ORGANIZATION_SUSPENDED,
        /** No organization selected (FleetOps-Organization header missing). */
        ORGANIZATION_REQUIRED,
        /** The caller's roles don't allow this (only owners and admins manage people; see the rules). */
        NOT_ALLOWED,
        /** Nobody changes their own roles. */
        OWN_ROLES,
        /** No such invitation or member in this organization, or not in a state that allows this. */
        NOT_FOUND,
        /** Unknown, used, revoked or expired invitation, or one for another email address. */
        INVITATION_NOT_VALID,
        /** The signed-in person's email address isn't verified. */
        EMAIL_NOT_VERIFIED,
        /** The verified email address already belongs to another FleetOps account. */
        EMAIL_IN_USE,
        /** That person is already an active member. */
        ALREADY_MEMBER,
        /** The change would leave the organization without an active owner. */
        LAST_OWNER,
        /** Missing or unknown roles, or a bad email address. */
        INVALID_REQUEST,
        /** The invitation can't be sent right now (email delivery not set up or failing). */
        DELIVERY_UNAVAILABLE,
        /** The identity provider couldn't be asked about the person's email right now. */
        IDENTITY_UNAVAILABLE,
        /** A login can't be created right now (not configured or the identity provider failed). */
        LOGIN_SETUP_UNAVAILABLE
    }

    private final Kind kind;

    public MembershipProblem(Kind kind) {
        super(kind.name(), null, false, false);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
