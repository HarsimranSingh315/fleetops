package ca.fleetops.platform.membership.infrastructure;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import ca.fleetops.platform.membership.application.LoginSetup;
import ca.fleetops.platform.membership.application.MembershipProblem;

/**
 * {@link LoginSetup} with the Auth0 Management API (ID-3b; verified on the dev tenant in step 0, #17).
 * Uses only {@code read:users}, {@code create:users} and {@code create:user_tickets}. The management token
 * is reused until a minute before it expires (the free plan allows 1,000 machine-to-machine tokens a
 * month). Nothing secret is logged: not the client secret, the token, the password or the link.
 */
final class Auth0LoginSetup implements LoginSetup {

    static final int LINK_LIFETIME_SECONDS = 3600;
    private static final Logger LOG = LoggerFactory.getLogger(Auth0LoginSetup.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final IdentityAdminProperties settings;
    private final RestClient client;
    private final Clock clock;
    private String token;
    private Instant tokenExpires = Instant.EPOCH;

    Auth0LoginSetup(IdentityAdminProperties settings, Clock clock) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(10));
        this.settings = settings;
        this.client = RestClient.builder().baseUrl(settings.baseUrl()).requestFactory(factory).build();
        this.clock = clock;
    }

    @Override
    public Optional<String> setPasswordLink(String email) {
        try {
            String userId = null;
            for (Map<?, ?> user : usersByEmail(email)) {
                if (count(user.get("logins_count")) > 0 || !inConnection(user)) {
                    // Already used, or a login of another kind (e.g. Google): sign in instead.
                    return Optional.empty();
                }
                userId = (String) user.get("user_id");
            }
            if (userId == null) {
                userId = createUser(email);
            }
            return Optional.of(ticket(userId));
        } catch (RestClientException | ClassCastException | NullPointerException e) {
            // Only the kind of failure and the HTTP status: never the token, the link, the secret or the email.
            LOG.warn("Auth0 login set-up failed: {}{}", e.getClass().getSimpleName(),
                    e instanceof RestClientResponseException r ? " (HTTP " + r.getStatusCode().value() + ")" : "");
            throw new MembershipProblem(MembershipProblem.Kind.LOGIN_SETUP_UNAVAILABLE);
        }
    }

    private List<Map<?, ?>> usersByEmail(String email) {
        @SuppressWarnings("unchecked")
        List<Map<?, ?>> users = client.get()
                .uri(b -> b.path("/api/v2/users-by-email").queryParam("email", email).build())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + managementToken())
                .retrieve().body(List.class);
        return users == null ? List.of() : users;
    }

    private String createUser(String email) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("connection", settings.connection());
        body.put("email", email);
        body.put("email_verified", false);
        body.put("verify_email", false);
        // Never shown to anyone: the person sets their own password through the one-time link.
        body.put("password", randomPassword());
        Map<?, ?> created = client.post().uri("/api/v2/users")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + managementToken())
                .contentType(MediaType.APPLICATION_JSON).body(body)
                .retrieve().body(Map.class);
        return (String) created.get("user_id");
    }

    private String ticket(String userId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("user_id", userId);
        body.put("ttl_sec", LINK_LIFETIME_SECONDS);
        body.put("mark_email_as_verified", true);
        if (settings.webClientId() != null) {
            body.put("client_id", settings.webClientId());
        }
        Map<?, ?> ticket = client.post().uri("/api/v2/tickets/password-change")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + managementToken())
                .contentType(MediaType.APPLICATION_JSON).body(body)
                .retrieve().body(Map.class);
        String link = (String) ticket.get("ticket");
        if (link == null || !link.startsWith("http")) {
            throw new MembershipProblem(MembershipProblem.Kind.LOGIN_SETUP_UNAVAILABLE);
        }
        return link;
    }

    private synchronized String managementToken() {
        Instant now = clock.instant();
        if (token != null && now.isBefore(tokenExpires)) {
            return token;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("grant_type", "client_credentials");
        body.put("client_id", settings.clientId());
        body.put("client_secret", settings.clientSecret());
        body.put("audience", "https://" + settings.domain() + "/api/v2/");
        Map<?, ?> answer = client.post().uri("/oauth/token")
                .contentType(MediaType.APPLICATION_JSON).body(body)
                .retrieve().body(Map.class);
        token = (String) answer.get("access_token");
        long lifetime = count(answer.get("expires_in"));
        tokenExpires = now.plusSeconds(Math.max(0, lifetime - 60));
        return token;
    }

    private boolean inConnection(Map<?, ?> user) {
        Object identities = user.get("identities");
        if (!(identities instanceof List<?> list)) {
            return false;
        }
        return list.stream().anyMatch(i -> i instanceof Map<?, ?> m && settings.connection().equals(m.get("connection")));
    }

    private static long count(Object value) {
        return value instanceof Number number ? number.longValue() : 0;
    }

    private static String randomPassword() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        // Letters, digits and symbols, so any Auth0 password policy is met.
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) + "aA1!";
    }
}
