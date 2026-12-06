package ca.fleetops.platform.membership.infrastructure;

import java.time.Clock;
import java.util.Set;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import ca.fleetops.platform.membership.application.InvitationDelivery;
import ca.fleetops.platform.membership.application.LoginSetup;
import ca.fleetops.platform.membership.application.MembershipProblem;
import ca.fleetops.platform.membership.application.VerifiedEmailLookup;
import ca.fleetops.platform.security.SecurityProperties;

/**
 * Wiring for invitations (ID-3).
 * <ul>
 *   <li>Email: sent through SMTP when {@code FLEETOPS_MAIL_HOST} is set (Mailpit locally). Otherwise every
 *       invitation is refused with "can't be sent right now", so nothing is saved that nobody could
 *       receive.</li>
 *   <li>Logins: created through Auth0 when the machine-to-machine app is configured. Otherwise invited
 *       people sign in with a login they already have.</li>
 *   <li>Staging and production refuse test-only overrides and plain-http addresses.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ InvitationProperties.class, IdentityAdminProperties.class })
public class MembershipConfiguration {

    private static final Set<String> STRICT = Set.of("staging", "production");

    @Bean
    VerifiedEmailLookup verifiedEmailLookup(SecurityProperties security, InvitationProperties invitations) {
        if (invitations.userinfoUri() != null && STRICT.contains(security.environment())) {
            throw new IllegalStateException(
                    "FLEETOPS_INVITATIONS_USERINFO_URI must not be set in " + security.environment() + "; it comes from the issuer");
        }
        String uri = invitations.userinfoUri();
        if (uri == null && security.issuer() != null) {
            uri = (security.issuer().endsWith("/") ? security.issuer() : security.issuer() + "/") + "userinfo";
        }
        return new UserInfoEmailLookup(uri);
    }

    @Bean
    InvitationDelivery invitationDelivery(SecurityProperties security, InvitationProperties invitations) {
        if (invitations.mailHost() == null || invitations.webBaseUrl() == null) {
            return invitation -> {
                throw new MembershipProblem(MembershipProblem.Kind.DELIVERY_UNAVAILABLE);
            };
        }
        if (STRICT.contains(security.environment()) && !invitations.webBaseUrl().startsWith("https://")) {
            throw new IllegalStateException("APP_BASE_URL must be https in " + security.environment());
        }
        JavaMailSenderImpl mail = new JavaMailSenderImpl();
        mail.setHost(invitations.mailHost());
        mail.setPort(invitations.mailPort());
        mail.getJavaMailProperties().put("mail.smtp.connectiontimeout", "5000");
        mail.getJavaMailProperties().put("mail.smtp.timeout", "10000");
        mail.getJavaMailProperties().put("mail.smtp.writetimeout", "10000");
        return new EmailInvitationDelivery(mail, invitations.mailFrom(), invitations.webBaseUrl());
    }

    @Bean
    LoginSetup loginSetup(SecurityProperties security, IdentityAdminProperties admin) {
        if (!admin.configured()) {
            return email -> {
                throw new MembershipProblem(MembershipProblem.Kind.LOGIN_SETUP_UNAVAILABLE);
            };
        }
        if (STRICT.contains(security.environment()) && admin.managementUrl() != null) {
            throw new IllegalStateException("FLEETOPS_AUTH0_MGMT_URL must not be set in " + security.environment());
        }
        return new Auth0LoginSetup(admin, Clock.systemUTC());
    }
}
