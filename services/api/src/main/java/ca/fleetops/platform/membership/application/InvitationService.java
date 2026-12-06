package ca.fleetops.platform.membership.application;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.dao.DataAccessException;

import ca.fleetops.platform.authorization.Permission;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Invitations (ID-3a, PLT-04; identity plan 10.4).
 * <ul>
 *   <li>Owners and admins invite an email address into the selected organization with chosen roles
 *       ({@link Roles}). The invitation lasts 7 days and works once. A new invitation to the same address
 *       replaces the open one.</li>
 *   <li>The token is sent only through {@link InvitationDelivery}; it is never returned, logged or stored
 *       (only its hash is).</li>
 *   <li>Accepting needs a signed-in identity whose <em>verified</em> email equals the invitation's email;
 *       {@code fleetops.accept_invitation} does the rest in one transaction.</li>
 * </ul>
 */
@Service
public class InvitationService {

    public record InvitationView(UUID id, String email, List<String> roles, String status, Instant createdAt,
            Instant expiresAt, String invitedBy) {
    }

    /** What the holder of a token may see about an open invitation (ID-3b). */
    public record OpenInvitation(String organizationName, String email, Instant expiresAt) {
    }

    /**
     * How the invited person continues: {@code set-password} with a one-time link (valid 1 hour), or
     * {@code existing-login} when that email already has a login (sign in instead).
     */
    public record LoginSetupResult(String next, String setPasswordUrl) {
    }

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+$");

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final InvitationDelivery delivery;
    private final VerifiedEmailLookup emails;
    private final LoginSetup logins;

    public InvitationService(JdbcTemplate jdbc, TransactionTemplate transactions, InvitationDelivery delivery,
            VerifiedEmailLookup emails, LoginSetup logins) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.delivery = delivery;
        this.emails = emails;
        this.logins = logins;
    }

    /**
     * The open invitation for {@code token}, for the accept page. Needs no sign-in: holding the token is
     * what entitles someone to see it. Unknown, used, revoked and expired tokens all get
     * {@code INVITATION_NOT_VALID}.
     */
    public OpenInvitation open(String token) {
        if (!InvitationTokens.looksValid(token)) {
            throw new MembershipProblem(MembershipProblem.Kind.INVITATION_NOT_VALID);
        }
        String hash = InvitationTokens.hash(token);
        List<OpenInvitation> found = transactions.execute(status -> jdbc.query(
                "SELECT organization_name, email, expires_at FROM fleetops.open_invitation(?)",
                (rs, n) -> new OpenInvitation(rs.getString(1), rs.getString(2), rs.getTimestamp(3).toInstant()), hash));
        if (found == null || found.isEmpty()) {
            throw new MembershipProblem(MembershipProblem.Kind.INVITATION_NOT_VALID);
        }
        return found.get(0);
    }

    /**
     * "Set up my login" on the accept page (ID-3b). Creates the invited email's login if it has none, and
     * returns a one-time link to set a password. The link is created only now, on the person's click, so
     * an email scanner opening the invitation link can't use it up (#17, step 0).
     */
    public LoginSetupResult setUpLogin(String token) {
        OpenInvitation invitation = open(token);
        return logins.setPasswordLink(invitation.email())
                .map(url -> new LoginSetupResult("set-password", url))
                .orElseGet(() -> new LoginSetupResult("existing-login", null));
    }

    /**
     * The permission check for inviting with these roles, against the caller's CURRENT roles. Runs inside
     * the idempotent command's transaction before a stored response is returned or the command runs
     * (FND-11; founder review on #15).
     */
    public void requireMayInvite(List<String> requestedRoles) {
        Caller.organization();
        List<String> roles = Roles.checked(requestedRoles);
        Caller caller = Caller.load(jdbc);
        Roles.requireMayGrant(caller.roles(), roles, Permission.INVITATIONS_MANAGE);
    }

    /** Invites {@code email} into the selected organization. The invitation is saved only if it was sent. */
    public InvitationView invite(String email, List<String> requestedRoles) {
        Caller.organization();
        String address = email == null ? "" : email.trim();
        if (!EMAIL.matcher(address).matches() || address.length() > 320) {
            throw new MembershipProblem(MembershipProblem.Kind.INVALID_REQUEST);
        }
        List<String> roles = Roles.checked(requestedRoles);
        return transactions.execute(status -> {
            Caller caller = Caller.load(jdbc);
            Roles.requireMayGrant(caller.roles(), roles, Permission.INVITATIONS_MANAGE);
            Integer members = jdbc.queryForObject("""
                    SELECT count(*) FROM fleetops.membership m JOIN fleetops.user_account u ON u.id = m.user_id
                    WHERE m.status = 'active' AND lower(u.email) = lower(?)""", Integer.class, address);
            if (members != null && members > 0) {
                throw new MembershipProblem(MembershipProblem.Kind.ALREADY_MEMBER);
            }
            jdbc.update("""
                    UPDATE fleetops.invitation SET status = 'revoked', revoked_at = now()
                    WHERE organization_id = ? AND lower(email) = lower(?) AND status = 'pending'""",
                    caller.organizationId(), address);
            String token = InvitationTokens.newToken();
            InvitationView saved = jdbc.queryForObject("""
                    INSERT INTO fleetops.invitation
                        (organization_id, email, roles, token_hash, invited_by_membership, expires_at)
                    VALUES (?, ?, ?::text[], ?, ?, now() + interval '7 days')
                    RETURNING id, created_at, expires_at""",
                    (rs, n) -> new InvitationView(rs.getObject(1, UUID.class), address, roles, "pending",
                            rs.getTimestamp(2).toInstant(), rs.getTimestamp(3).toInstant(), null),
                    caller.organizationId(), address, "{" + String.join(",", roles) + "}",
                    InvitationTokens.hash(token), caller.membershipId());
            String organizationName = jdbc.queryForObject(
                    "SELECT name FROM fleetops.organization WHERE id = ?", String.class, caller.organizationId());
            String inviter = jdbc.queryForObject(
                    "SELECT display_name FROM fleetops.user_account WHERE id = ?", String.class, caller.userId());
            // Inside the transaction on purpose: if sending fails, the invitation is not saved.
            delivery.send(new InvitationDelivery.Invitation(address, organizationName, inviter, roles, token,
                    saved.expiresAt()));
            return new InvitationView(saved.id(), saved.email(), saved.roles(), saved.status(), saved.createdAt(),
                    saved.expiresAt(), inviter);
        });
    }

    /** Invitations of the selected organization, newest first (owners and admins only). */
    public List<InvitationView> list() {
        Caller.organization();
        return transactions.execute(status -> {
            requireManager(Caller.load(jdbc));
            return jdbc.query("""
                    SELECT i.id, i.email, i.roles,
                           CASE WHEN i.status = 'pending' AND i.expires_at <= now() THEN 'expired' ELSE i.status END,
                           i.created_at, i.expires_at, u.display_name
                    FROM fleetops.invitation i
                    JOIN fleetops.membership m ON m.organization_id = i.organization_id AND m.id = i.invited_by_membership
                    LEFT JOIN fleetops.user_account u ON u.id = m.user_id
                    ORDER BY i.created_at DESC
                    LIMIT 200""",
                    (rs, n) -> new InvitationView(rs.getObject(1, UUID.class), rs.getString(2),
                            Caller.strings(rs.getArray(3)), rs.getString(4), instant(rs.getTimestamp(5)),
                            instant(rs.getTimestamp(6)), rs.getString(7)));
        });
    }

    /** Revokes an open invitation of the selected organization (owners and admins only). */
    public void revoke(UUID invitationId) {
        Caller.organization();
        transactions.executeWithoutResult(status -> {
            requireManager(Caller.load(jdbc));
            int changed = jdbc.update("""
                    UPDATE fleetops.invitation SET status = 'revoked', revoked_at = now()
                    WHERE id = ? AND status = 'pending' AND expires_at > now()""", invitationId);
            if (changed != 1) {
                throw new MembershipProblem(MembershipProblem.Kind.NOT_FOUND);
            }
        });
    }

    /**
     * Accepts an invitation for the signed-in identity. Works for people with no FleetOps account yet.
     *
     * @return the organization joined
     */
    public UUID accept(String token, String issuer, String subject, String accessToken) {
        if (!InvitationTokens.looksValid(token)) {
            throw new MembershipProblem(MembershipProblem.Kind.INVITATION_NOT_VALID);
        }
        VerifiedEmailLookup.VerifiedPerson person = emails.verifiedPerson(accessToken)
                .orElseThrow(() -> new MembershipProblem(MembershipProblem.Kind.EMAIL_NOT_VERIFIED));
        String hash = InvitationTokens.hash(token);
        try {
            return transactions.execute(status -> jdbc.queryForObject(
                    "SELECT fleetops.accept_invitation(?, ?, ?, ?, ?)", UUID.class,
                    hash, issuer, subject, person.email().toLowerCase(Locale.ROOT), person.name()));
        } catch (DataAccessException e) {
            String state = Caller.sqlState(e);
            if (Caller.INVITATION_NOT_VALID_STATE.equals(state) || Caller.ORGANIZATION_CLOSED_STATE.equals(state)) {
                throw new MembershipProblem(MembershipProblem.Kind.INVITATION_NOT_VALID);
            }
            if (Caller.UNIQUE_VIOLATION_STATE.equals(state)) {
                throw new MembershipProblem(MembershipProblem.Kind.EMAIL_IN_USE);
            }
            if (Caller.ORGANIZATION_SUSPENDED_STATE.equals(state)) {
                throw new MembershipProblem(MembershipProblem.Kind.ORGANIZATION_SUSPENDED);
            }
            throw e;
        }
    }

    private static void requireManager(Caller caller) {
        Roles.require(caller.roles(), Permission.INVITATIONS_MANAGE);
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
