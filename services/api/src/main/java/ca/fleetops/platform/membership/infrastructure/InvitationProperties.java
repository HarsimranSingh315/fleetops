package ca.fleetops.platform.membership.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Invitation settings (ID-3).
 *
 * @param userinfoUri optional; defaults to the issuer's {@code userinfo} endpoint (Auth0:
 *                    {@code https://<tenant>/userinfo}). Only for tests; refused in staging and production.
 */
@ConfigurationProperties("fleetops.invitations")
public record InvitationProperties(String userinfoUri) {

    public InvitationProperties {
        userinfoUri = userinfoUri == null || userinfoUri.isBlank() ? null : userinfoUri.trim();
    }
}
