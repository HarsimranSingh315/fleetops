package ca.fleetops.platform.membership.infrastructure;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import ca.fleetops.platform.membership.application.MembershipProblem;
import ca.fleetops.platform.membership.application.VerifiedEmailLookup;

/**
 * Reads the person's email from the identity provider's OpenID Connect userinfo endpoint, called with the
 * person's own access token (Auth0 access tokens for FleetOps include the {@code /userinfo} audience). Only
 * an email marked {@code email_verified: true} counts. The token is never logged.
 */
final class UserInfoEmailLookup implements VerifiedEmailLookup {

    private final RestClient client;
    private final String userinfoUri;

    UserInfoEmailLookup(String userinfoUri) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(5));
        this.client = RestClient.builder().requestFactory(factory).build();
        this.userinfoUri = userinfoUri;
    }

    @Override
    public Optional<VerifiedPerson> verifiedPerson(String accessToken) {
        if (userinfoUri == null) {
            throw new MembershipProblem(MembershipProblem.Kind.IDENTITY_UNAVAILABLE);
        }
        Map<?, ?> claims;
        try {
            claims = client.get().uri(userinfoUri)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .retrieve()
                    .body(Map.class);
        } catch (HttpClientErrorException e) {
            // The provider doesn't accept this token for userinfo: no verified email.
            return Optional.empty();
        } catch (RestClientException e) {
            throw new MembershipProblem(MembershipProblem.Kind.IDENTITY_UNAVAILABLE);
        }
        if (claims == null || !Boolean.TRUE.equals(claims.get("email_verified"))
                || !(claims.get("email") instanceof String email) || email.isBlank()) {
            return Optional.empty();
        }
        Object name = claims.get("name");
        return Optional.of(new VerifiedPerson(email.trim(), name instanceof String text ? text : null));
    }
}
