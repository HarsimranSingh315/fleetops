package ca.fleetops.platform.security;

import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.StaticHeadersWriter;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;

import ca.fleetops.platform.audit.AuditLog;
import ca.fleetops.platform.authorization.AccessInventory;
import ca.fleetops.platform.tenancy.application.IdentityResolver;
import ca.fleetops.platform.tenancy.application.MembershipGate;

/**
 * The API as an OAuth 2.0 resource server (ADR-0005, ID-1). Deny by default: only health/info are
 * public; {@code GET /api/v1/me} and accepting an invitation are open to any signed-in person. Every later
 * business route is added here with its role rule and negative tests (SEC-07, ID-4). The invitation and
 * membership routes (ID-3a) need a signed-in person here; their owner/admin rules depend on the person's
 * roles in the selected organization, so {@code MemberService} and {@code InvitationService} check them
 * inside the same transaction as the change.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SecurityProperties.class)
public class SecurityConfiguration {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfiguration.class);

    @Bean
    JwtDecoder jwtDecoder(SecurityProperties properties) {
        List<String> problems = properties.problems();
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Unsafe identity configuration: " + String.join("; ", problems));
        }
        if (!properties.configured()) {
            log.warn("Sign-in is not configured (FLEETOPS_AUTH_ISSUER empty): every access token is refused");
            return FailClosedJwtDecoder.refuseAll();
        }
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(properties.effectiveJwkSetUri())
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                // RFC 9068 access tokens only: an ID token (typ JWT) is refused here.
                .jwtProcessorCustomizer(processor -> processor.setJWSTypeVerifier(
                        new DefaultJOSEObjectTypeVerifier<>(new JOSEObjectType("at+jwt"), new JOSEObjectType("application/at+jwt"))))
                .build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(),
                new JwtIssuerValidator(properties.issuer()),
                required(JwtClaimNames.EXP), required(JwtClaimNames.SUB),
                audience(properties.audience()),
                accessTokenType()));
        return new FailClosedJwtDecoder(decoder);
    }

    /** The API only answers JSON: nothing in an answer may load, run or be framed (FND-17, SEC-14). */
    static final String API_CONTENT_SECURITY_POLICY = "default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'";

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, JwtDecoder jwtDecoder, IdentityResolver identities,
            MembershipGate gate, AuditLog audit, AccessInventory inventory) throws Exception {
        http
            .authorizeHttpRequests(routes -> routes
                .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/me").authenticated()
                .requestMatchers(HttpMethod.POST, TenantRequestFilter.ACCEPT_INVITATION).authenticated()
                // ID-3b: only the holder of a valid invitation token gets anything from these two.
                .requestMatchers(HttpMethod.POST, "/api/v1/invitations/lookup", "/api/v1/invitations/login-setup").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/invitations").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/invitations").authenticated()
                .requestMatchers(HttpMethod.DELETE, "/api/v1/invitations/*").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/memberships").authenticated()
                .requestMatchers(HttpMethod.PATCH, "/api/v1/memberships/*/roles").authenticated()
                .requestMatchers(HttpMethod.DELETE, "/api/v1/memberships/*").authenticated()
                // WF-01 (#81): orders and the dispatch board; permissions are checked by @Access and the services.
                .requestMatchers(HttpMethod.POST, "/api/v1/orders").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/loads", "/api/v1/loads/*").authenticated()
                // WF-02 (#87): assigning a driver and truck, and checking who is free.
                .requestMatchers(HttpMethod.POST, "/api/v1/loads/*/assignment").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/resources/availability").authenticated()
                // WF-03 (#91): dispatch, and stop events recorded by the office.
                .requestMatchers(HttpMethod.POST, "/api/v1/loads/*/dispatch", "/api/v1/loads/*/stops/*/events").authenticated()
                // WF-03 slice B (#91): proof of delivery; uploads are virus-scanned before they are stored.
                .requestMatchers(HttpMethod.POST, "/api/v1/loads/*/documents").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/loads/*/documents", "/api/v1/loads/*/documents/*/content",
                        "/api/v1/documents/pods").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/loads/*/charges", "/api/v1/loads/*/charges/*/approve",
                        "/api/v1/loads/*/charges/*/reject", "/api/v1/loads/*/charges/*/void",
                        "/api/v1/loads/*/charges/*/withdraw").authenticated()
                .requestMatchers(HttpMethod.PUT, "/api/v1/loads/*/charges/*").authenticated()
                // WF-04 A3a follow-up (#122): reading charges, and the sole-approver exception.
                .requestMatchers(HttpMethod.GET, "/api/v1/loads/*/charges", "/api/v1/loads/*/charges/*", "/api/v1/billing/policy").authenticated()
                .requestMatchers(HttpMethod.PUT, "/api/v1/billing/policy").authenticated()
                // WF-04 A1 (#103): the read-only billing readiness queue.
                .requestMatchers(HttpMethod.GET, "/api/v1/billing/readiness").authenticated()
                // WF-04 A2 (#113): customer billing profiles and the customer paying for an order.
                .requestMatchers(HttpMethod.GET, "/api/v1/customers", "/api/v1/customers/*", "/api/v1/orders/*/customer", "/api/v1/orders/*/terms").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/customers", "/api/v1/orders/*/terms").authenticated()
                .requestMatchers(HttpMethod.PUT, "/api/v1/customers/*", "/api/v1/orders/*/customer").authenticated()
                // #153: load owners and work assignments.
                .requestMatchers(HttpMethod.PUT, "/api/v1/loads/*/owner").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/loads/*/owner", "/api/v1/work/items/*/assignment").authenticated()
                // G-5 (#94): who can take an item, and names for the work list.
                .requestMatchers(HttpMethod.GET, "/api/v1/work/items/*/eligible-assignees", "/api/v1/work/people").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/v1/work/items/*/assign", "/api/v1/work/items/*/claim",
                        "/api/v1/work/items/*/release").authenticated()
                // G-1 (#155): the action-required list.
                .requestMatchers(HttpMethod.GET, "/api/v1/work/action-required").authenticated()
                // WF-04 A4.2 (#147): receipts uploaded by accounting.
                .requestMatchers(HttpMethod.POST, "/api/v1/loads/*/receipts").authenticated()
                // WF-04 A4 (#142): problems, disputes and billing holds on a load.
                .requestMatchers(HttpMethod.POST, "/api/v1/loads/*/problems", "/api/v1/loads/*/problems/*/resolve",
                        "/api/v1/loads/*/problems/*/cancel", "/api/v1/loads/*/problems/*/release-hold").authenticated()
                .requestMatchers(HttpMethod.PUT, "/api/v1/loads/*/problems/*").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/loads/*/problems", "/api/v1/loads/*/problems/*").authenticated()
                .anyRequest().denyAll())
            .oauth2ResourceServer(resource -> resource
                .jwt(jwt -> jwt.decoder(jwtDecoder))
                .authenticationEntryPoint((request, response, e) -> ProblemResponses.unauthorized(response))
                .accessDeniedHandler((request, response, e) -> ProblemResponses.forbidden(response)))
            .exceptionHandling(errors -> errors
                .authenticationEntryPoint((request, response, e) -> ProblemResponses.unauthorized(response))
                .accessDeniedHandler((request, response, e) -> ProblemResponses.forbidden(response)))
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            // Bearer tokens only (sent by the web server, never a browser cookie), so CSRF doesn't apply here;
            // the web app protects its own cookie-based routes (ID-2).
            // FND-17 (SEC-14): security headers on every answer, errors included. Spring Security's defaults
            // stay (nosniff, frame DENY, no-store caching, HSTS over HTTPS); these add a policy that lets a
            // JSON answer do nothing in a browser, no referrer, no device features, and an isolated opener.
            .headers(headers -> headers
                .frameOptions(frame -> frame.deny())
                .addHeaderWriter(new StaticHeadersWriter("Content-Security-Policy", API_CONTENT_SECURITY_POLICY))
                .addHeaderWriter(new StaticHeadersWriter("Referrer-Policy", "no-referrer"))
                .addHeaderWriter(new StaticHeadersWriter("Permissions-Policy", "camera=(), microphone=(), geolocation=(), payment=(), usb=()"))
                .addHeaderWriter(new StaticHeadersWriter("Cross-Origin-Opener-Policy", "same-origin"))
                .addHeaderWriter(new StaticHeadersWriter("Cross-Origin-Resource-Policy", "same-origin")))
            .csrf(csrf -> csrf.disable())
            .httpBasic(basic -> basic.disable())
            .formLogin(form -> form.disable())
            // FND-16: the refusal recorder goes first, so it runs around the tenant filter and sees its answers.
            .addFilterAfter(new RefusalAuditFilter(audit, inventory), BearerTokenAuthenticationFilter.class)
            .addFilterAfter(new TenantRequestFilter(identities, gate), BearerTokenAuthenticationFilter.class);
        return http.build();
    }

    private static OAuth2TokenValidator<Jwt> required(String claim) {
        return jwt -> jwt.getClaims().get(claim) != null
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "missing " + claim, null));
    }

    private static OAuth2TokenValidator<Jwt> audience(String audience) {
        return jwt -> jwt.getAudience() != null && jwt.getAudience().contains(audience)
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "wrong audience", null));
    }

    private static OAuth2TokenValidator<Jwt> accessTokenType() {
        return jwt -> {
            Object typ = jwt.getHeaders().get("typ");
            String type = typ == null ? "" : typ.toString().toLowerCase(Locale.ROOT);
            return type.equals("at+jwt") || type.equals("application/at+jwt")
                    ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "not an access token", null));
        };
    }
}
