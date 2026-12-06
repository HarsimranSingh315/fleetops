package ca.fleetops.platform.membership.infrastructure;

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import ca.fleetops.platform.membership.application.InvitationDelivery;
import ca.fleetops.platform.membership.application.MembershipProblem;

/**
 * Sends the invitation as a plain-text email (ID-3b). The link carries the token in the URL fragment
 * ({@code #token=...}): browsers never send the fragment to a server, so it doesn't reach web server logs,
 * referrers or link scanners' requests. The email contains no Auth0 link; that is created only when the
 * person clicks "Set up my login" (#17, step 0).
 */
final class EmailInvitationDelivery implements InvitationDelivery {

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d MMMM yyyy, HH:mm 'UTC'", Locale.ENGLISH)
            .withZone(ZoneOffset.UTC);

    private final JavaMailSender mail;
    private final String from;
    private final String webBaseUrl;

    EmailInvitationDelivery(JavaMailSender mail, String from, String webBaseUrl) {
        this.mail = mail;
        this.from = from;
        this.webBaseUrl = webBaseUrl;
    }

    @Override
    public void send(Invitation invitation) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(invitation.email());
        message.setSubject("You're invited to " + invitation.organizationName() + " on FleetOps");
        message.setText(body(invitation));
        try {
            mail.send(message);
        } catch (MailException e) {
            throw new MembershipProblem(MembershipProblem.Kind.DELIVERY_UNAVAILABLE);
        }
    }

    String body(Invitation invitation) {
        String inviter = invitation.invitedBy() == null || invitation.invitedBy().isBlank() ? "Someone" : invitation.invitedBy();
        return inviter + " invited you to join " + invitation.organizationName() + " on FleetOps as "
                + String.join(", ", invitation.roles()) + ".\n\n"
                + "Open this link to accept. It works once and expires on " + WHEN.format(invitation.expiresAt()) + ":\n\n"
                + webBaseUrl + "/invitations/accept#token=" + invitation.token() + "\n\n"
                + "If you don't have a FleetOps login yet, you can set one up from that page.\n"
                + "If you weren't expecting this invitation, ignore this email.\n";
    }
}
