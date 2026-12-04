package ca.fleetops.platform.security;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Identity settings (ADR-0005, identity plan 10.7). Each environment has its own Auth0 tenant.
 *
 * @param environment  local, test, ci, staging or production
 * @param issuer       the token issuer, e.g. {@code https://fleetops-prod.ca.auth0.com/} (blank = sign-in
 *                     not configured: every token is refused; not allowed in staging or production)
 * @param audience     the FleetOps API identifier configured in Auth0
 * @param jwkSetUri    optional; defaults to the issuer's {@code .well-known/jwks.json}. Only for tests
 */
@ConfigurationProperties("fleetops.security")
public record SecurityProperties(String environment, String issuer, String audience, String jwkSetUri) {

    private static final Set<String> STRICT = Set.of("staging", "production");

    public SecurityProperties {
        environment = blankToNull(environment) == null ? "local" : environment.trim().toLowerCase(Locale.ROOT);
        issuer = blankToNull(issuer);
        audience = blankToNull(audience);
        jwkSetUri = blankToNull(jwkSetUri);
    }

    public boolean configured() {
        return issuer != null && audience != null;
    }

    public String effectiveJwkSetUri() {
        if (jwkSetUri != null) {
            return jwkSetUri;
        }
        return (issuer.endsWith("/") ? issuer : issuer + "/") + ".well-known/jwks.json";
    }

    /** Problems that make start-up unsafe; empty when fine. Staging and production are strict. */
    public List<String> problems() {
        List<String> problems = new ArrayList<>();
        if (!STRICT.contains(environment)) {
            if (issuer != null && audience == null) {
                problems.add("FLEETOPS_AUTH_AUDIENCE is required when FLEETOPS_AUTH_ISSUER is set");
            }
            return problems;
        }
        if (!configured()) {
            problems.add("FLEETOPS_AUTH_ISSUER and FLEETOPS_AUTH_AUDIENCE are required in " + environment);
            return problems;
        }
        URI uri = URI.create(issuer);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            problems.add("issuer must use https in " + environment);
        }
        if (host.isEmpty() || host.equals("localhost") || host.startsWith("127.") || host.equals("::1")
                || host.endsWith(".local") || host.endsWith(".test") || host.endsWith(".example")
                || host.endsWith(".invalid")) {
            problems.add("issuer host '" + host + "' is not allowed in " + environment);
        }
        for (String label : host.split("[.-]")) {
            if (label.equals("dev") || label.equals("development") || label.equals("test")) {
                problems.add("issuer '" + host + "' looks like a development or test tenant");
                break;
            }
        }
        if (jwkSetUri != null) {
            problems.add("FLEETOPS_AUTH_JWK_SET_URI must not be set in " + environment + "; keys come from the issuer");
        }
        return problems;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
