package ca.fleetops.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** ID-1 (#60), identity plan 10.7: production never accepts development issuers, http or test keys. */
class SecurityPropertiesTest {

    private static final String PROD_ISSUER = "https://fleetops.ca.auth0.com/";

    @Test
    void PLT03_productionAcceptsItsOwnHttpsIssuer() {
        assertThat(new SecurityProperties("production", PROD_ISSUER, "https://api.fleetops.ca", null).problems()).isEmpty();
    }

    @Test
    void PLT03_productionRequiresIssuerAndAudience() {
        assertThat(new SecurityProperties("production", null, null, null).problems()).isNotEmpty();
        assertThat(new SecurityProperties("staging", PROD_ISSUER, "", null).problems()).isNotEmpty();
    }

    @Test
    void PLT03_productionRefusesDevelopmentAndInsecureIssuers() {
        for (String issuer : new String[] {"http://fleetops.ca.auth0.com/", "https://localhost:8443/",
                "https://127.0.0.1/", "https://issuer.fleetops.test/", "https://fleetops-dev.ca.auth0.com/",
                "https://dev.fleetops.ca/", "https://auth.fleetops.local/"}) {
            assertThat(new SecurityProperties("production", issuer, "https://api.fleetops.ca", null).problems())
                    .as(issuer).isNotEmpty();
        }
    }

    @Test
    void PLT03_productionRefusesALocalKeySet() {
        assertThat(new SecurityProperties("production", PROD_ISSUER, "https://api.fleetops.ca",
                "http://127.0.0.1:9999/.well-known/jwks.json").problems()).isNotEmpty();
    }

    @Test
    void PLT03_localWithoutIssuerIsAllowedButRefusesAllTokens() {
        SecurityProperties local = new SecurityProperties(null, null, null, null);
        assertThat(local.environment()).isEqualTo("local");
        assertThat(local.problems()).isEmpty();
        assertThat(local.configured()).isFalse();
    }

    @Test
    void PLT03_keySetDefaultsToTheIssuers() {
        assertThat(new SecurityProperties("production", PROD_ISSUER, "a", null).effectiveJwkSetUri())
                .isEqualTo("https://fleetops.ca.auth0.com/.well-known/jwks.json");
    }
}
