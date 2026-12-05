package ca.fleetops.platform.membership.infrastructure;

import java.util.Set;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import ca.fleetops.platform.membership.application.InvitationDelivery;
import ca.fleetops.platform.membership.application.MembershipProblem;
import ca.fleetops.platform.membership.application.VerifiedEmailLookup;
import ca.fleetops.platform.security.SecurityProperties;

/**
 * Wiring for invitations (ID-3a). Email delivery arrives in ID-3b; until then every invitation is refused
 * with "can't be sent right now", so nothing is saved that nobody could receive.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(InvitationProperties.class)
public class MembershipConfiguration {

    private static final Set<String> STRICT = Set.of("staging", "production");

    @Bean
    VerifiedEmailLookup verifiedEmailLookup(SecurityProperties security, InvitationProperties invitations) {
        if (invitations.userinfoUri() != null && STRICT.contains(security.environment())) {
            throw new IllegalStateException(
                    "fleetops.invitations.userinfo-uri must not be set in " + security.environment() + "; it comes from the issuer");
        }
        String uri = invitations.userinfoUri();
        if (uri == null && security.issuer() != null) {
            uri = (security.issuer().endsWith("/") ? security.issuer() : security.issuer() + "/") + "userinfo";
        }
        return new UserInfoEmailLookup(uri);
    }

    @Bean
    InvitationDelivery invitationDelivery() {
        return invitation -> {
            throw new MembershipProblem(MembershipProblem.Kind.DELIVERY_UNAVAILABLE);
        };
    }
}
