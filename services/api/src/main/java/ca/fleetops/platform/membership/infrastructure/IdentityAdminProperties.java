package ca.fleetops.platform.membership.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The Auth0 machine-to-machine application FleetOps uses to create an invited person's login (ID-3b).
 * It must have only {@code read:users}, {@code create:users} and {@code create:user_tickets} on the
 * Auth0 Management API. The secret comes from the environment and is never logged.
 *
 * @param domain        the Auth0 tenant (same as the website's AUTH0_DOMAIN)
 * @param managementUrl optional base URL override, for tests only (refused in staging and production)
 * @param clientId      machine-to-machine client id; blank = not configured
 * @param clientSecret  machine-to-machine client secret
 * @param webClientId   the website's client id, so Auth0 knows where the person came from
 * @param connection    the Auth0 database connection for new logins
 */
@ConfigurationProperties("fleetops.identity-admin")
public record IdentityAdminProperties(String domain, String managementUrl, String clientId, String clientSecret,
        String webClientId, String connection) {

    public IdentityAdminProperties {
        domain = InvitationProperties.blankToNull(domain);
        managementUrl = InvitationProperties.blankToNull(managementUrl);
        clientId = InvitationProperties.blankToNull(clientId);
        clientSecret = InvitationProperties.blankToNull(clientSecret);
        webClientId = InvitationProperties.blankToNull(webClientId);
        connection = InvitationProperties.blankToNull(connection) == null ? "Username-Password-Authentication" : connection;
    }

    boolean configured() {
        return domain != null && clientId != null && clientSecret != null;
    }

    /** Base URL of the tenant's endpoints, without a trailing slash. */
    String baseUrl() {
        String base = managementUrl != null ? managementUrl : "https://" + domain;
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    @Override
    public String toString() {
        // Never print the secret.
        return "IdentityAdminProperties[domain=" + domain + ", clientId=" + clientId + ", configured=" + configured() + "]";
    }
}
