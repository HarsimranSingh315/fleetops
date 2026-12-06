package ca.fleetops.platform.membership.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Invitation settings (ID-3).
 *
 * @param userinfoUri optional; defaults to the issuer's {@code userinfo} endpoint (Auth0:
 *                    {@code https://<tenant>/userinfo}). Only for tests; refused in staging and production.
 * @param webBaseUrl  where the website runs; the email links to {@code <webBaseUrl>/invitations/accept}
 * @param mailHost    SMTP host (Mailpit locally); blank = invitations can't be sent
 * @param mailPort    SMTP port
 * @param mailFrom    sender shown in the email
 */
@ConfigurationProperties("fleetops.invitations")
public record InvitationProperties(String userinfoUri, String webBaseUrl, String mailHost, Integer mailPort,
        String mailFrom) {

    public InvitationProperties {
        userinfoUri = blankToNull(userinfoUri);
        webBaseUrl = blankToNull(webBaseUrl);
        if (webBaseUrl != null && webBaseUrl.endsWith("/")) {
            webBaseUrl = webBaseUrl.substring(0, webBaseUrl.length() - 1);
        }
        mailHost = blankToNull(mailHost);
        mailPort = mailPort == null ? 1025 : mailPort;
        mailFrom = blankToNull(mailFrom) == null ? "FleetOps <no-reply@fleetops.local>" : mailFrom.trim();
    }

    static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
