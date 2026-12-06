package ca.fleetops.platform.membership.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import ca.fleetops.platform.membership.application.InvitationDelivery.Invitation;
import ca.fleetops.platform.membership.application.MembershipProblem;
import ca.fleetops.platform.security.SecurityProperties;

/** ID-3b: the invitation email and the production safety checks of its wiring. Synthetic data only. */
class InvitationEmailTest {

    private static final String TOKEN = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-abcde";

    /** Captures messages instead of connecting to a mail server. */
    static final class Outbox extends JavaMailSenderImpl {
        final List<SimpleMailMessage> sent = new ArrayList<>();
        boolean failing;

        @Override
        public void send(SimpleMailMessage... messages) {
            if (failing) {
                throw new MailSendException("synthetic failure");
            }
            sent.addAll(List.of(messages));
        }
    }

    private final Invitation invitation = new Invitation("new.person@example.test", "Demo Carrier", "Demo Owner",
            List.of("dispatcher"), TOKEN, Instant.parse("2026-12-12T18:00:00Z"));

    @Test
    void PLT04_emailLinksToTheAcceptPageWithTheTokenOnlyInTheFragment() {
        Outbox outbox = new Outbox();
        new EmailInvitationDelivery(outbox, "FleetOps <no-reply@fleetops.local>", "http://localhost:3000").send(invitation);
        SimpleMailMessage message = outbox.sent.get(0);
        assertThat(message.getTo()).containsExactly("new.person@example.test");
        assertThat(message.getSubject()).isEqualTo("You're invited to Demo Carrier on FleetOps").doesNotContain(TOKEN);
        assertThat(message.getText())
                .contains("Demo Owner invited you to join Demo Carrier on FleetOps as dispatcher.")
                .contains("http://localhost:3000/invitations/accept#token=" + TOKEN)
                .contains("12 December 2026, 18:00 UTC")
                .doesNotContain("?token=")
                .doesNotContain("auth0");
        assertThat(message.getText().split(TOKEN, -1)).as("the token appears exactly once").hasSize(2);
    }

    @Test
    void PLT04_mailServerFailureAnswersCantBeSent() {
        Outbox outbox = new Outbox();
        outbox.failing = true;
        MembershipProblem problem = assertThrows(MembershipProblem.class,
                () -> new EmailInvitationDelivery(outbox, "f@example.test", "http://localhost:3000").send(invitation));
        assertThat(problem.kind()).isEqualTo(MembershipProblem.Kind.DELIVERY_UNAVAILABLE);
    }

    @Test
    void PLT04_withoutAMailServerInvitationsCantBeSent() {
        var delivery = new MembershipConfiguration().invitationDelivery(local(),
                new InvitationProperties(null, "http://localhost:3000", null, null, null));
        MembershipProblem problem = assertThrows(MembershipProblem.class, () -> delivery.send(invitation));
        assertThat(problem.kind()).isEqualTo(MembershipProblem.Kind.DELIVERY_UNAVAILABLE);
    }

    @Test
    void PLT04_productionRefusesTestOnlyOverridesAndPlainHttpLinks() {
        SecurityProperties production = new SecurityProperties("production", "https://fleetops.ca.auth0.com/",
                "https://api.fleetops.ca", null);
        MembershipConfiguration wiring = new MembershipConfiguration();
        assertThrows(IllegalStateException.class, () -> wiring.invitationDelivery(production,
                new InvitationProperties(null, "http://fleetops.example", "smtp.example", 587, null)));
        assertThrows(IllegalStateException.class, () -> wiring.verifiedEmailLookup(production,
                new InvitationProperties("http://127.0.0.1/userinfo", "https://app.fleetops.ca", null, null, null)));
        assertThrows(IllegalStateException.class, () -> wiring.loginSetup(production,
                new IdentityAdminProperties("fleetops.ca.auth0.com", "http://127.0.0.1:4000", "id", "secret", null, null)));
    }

    @Test
    void PLT04_withoutTheMachineToMachineAppPeopleSignInWithAnExistingLogin() {
        var logins = new MembershipConfiguration().loginSetup(local(),
                new IdentityAdminProperties("tenant.example.test", null, null, null, null, null));
        MembershipProblem problem = assertThrows(MembershipProblem.class, () -> logins.setPasswordLink("x@example.test"));
        assertThat(problem.kind()).isEqualTo(MembershipProblem.Kind.LOGIN_SETUP_UNAVAILABLE);
    }

    private static SecurityProperties local() {
        return new SecurityProperties("local", null, null, null);
    }
}
