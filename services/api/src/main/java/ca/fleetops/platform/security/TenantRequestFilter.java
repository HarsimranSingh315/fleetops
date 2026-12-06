package ca.fleetops.platform.security;

import java.io.IOException;
import java.util.Optional;
import java.util.UUID;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

import ca.fleetops.platform.audit.Refusals;
import ca.fleetops.platform.tenancy.application.IdentityResolver;
import ca.fleetops.platform.tenancy.application.MembershipGate;
import ca.fleetops.platform.tenancy.application.TenantAccessDenied;
import ca.fleetops.platform.tenancy.domain.ExternalIdentity;
import ca.fleetops.platform.tenancy.domain.TenantId;
import ca.fleetops.platform.tenancy.domain.UserId;

/**
 * Runs each authenticated request for the right person and organization (SEC-01, CR-28).
 *
 * <ul>
 *   <li>The person comes only from the validated access token (issuer + subject → active account).</li>
 *   <li>The {@value #ORGANIZATION_HEADER} header is untrusted input: it only names the organization the
 *       caller asks for. {@link MembershipGate} decides; a malformed, unknown, foreign, suspended, removed
 *       or closed organization all get the same 404.</li>
 *   <li>Without the header the request runs with no organization: own account and memberships only.</li>
 * </ul>
 * Requests without a token pass through untouched; the authorization rules then refuse them unless the
 * route is public.
 *
 * <p>One exception (ID-3a): {@code POST} {@value #ACCEPT_INVITATION} also runs for a valid identity that has
 * no active FleetOps account yet, because that is how an invited person gets one. It runs with no person
 * and no organization set, so it can read nothing; only {@code fleetops.accept_invitation} acts.
 */
final class TenantRequestFilter extends OncePerRequestFilter {

    static final String ORGANIZATION_HEADER = "FleetOps-Organization";
    static final String ACCEPT_INVITATION = "/api/v1/invitations/accept";

    private final IdentityResolver identities;
    private final MembershipGate gate;

    TenantRequestFilter(IdentityResolver identities, MembershipGate gate) {
        this.identities = identities;
        this.gate = gate;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken token)) {
            chain.doFilter(request, response);
            return;
        }
        Jwt jwt = token.getToken();
        Optional<UserId> user = identities.activeUser(new ExternalIdentity(String.valueOf(jwt.getIssuer()), jwt.getSubject()));
        if (user.isEmpty()) {
            if ("POST".equals(request.getMethod()) && ACCEPT_INVITATION.equals(request.getRequestURI())) {
                chain.doFilter(request, response);
                return;
            }
            ProblemResponses.forbidden(response);
            return;
        }
        String requested = request.getHeader(ORGANIZATION_HEADER);
        // FND-16: trusted facts for the refusal audit (RefusalAuditFilter), set by the server only.
        request.setAttribute(Refusals.ACTOR, user.get().value());
        try {
            if (requested == null) {
                gate.asPerson(user.get(), () -> proceed(chain, request, response));
            } else {
                TenantId organization = parse(requested);
                gate.asMember(user.get(), organization, () -> {
                    // Reached only after the membership check passed.
                    request.setAttribute(Refusals.ORGANIZATION, organization.value());
                    return proceed(chain, request, response);
                });
            }
        } catch (TenantAccessDenied denied) {
            Refusals.code(request, "not-found");
            ProblemResponses.notFound(response);
        } catch (ChainFailure failure) {
            failure.rethrow();
        }
    }

    private static TenantId parse(String header) {
        try {
            return new TenantId(UUID.fromString(header.trim()));
        } catch (IllegalArgumentException e) {
            throw new TenantAccessDenied();
        }
    }

    private static Void proceed(FilterChain chain, HttpServletRequest request, HttpServletResponse response) {
        try {
            chain.doFilter(request, response);
            return null;
        } catch (IOException | ServletException e) {
            throw new ChainFailure(e);
        }
    }

    /** Carries a checked exception from the rest of the filter chain through the gate's Supplier. */
    private static final class ChainFailure extends RuntimeException {
        ChainFailure(Exception cause) {
            super(cause);
        }

        void rethrow() throws IOException, ServletException {
            if (getCause() instanceof IOException io) {
                throw io;
            }
            throw (ServletException) getCause();
        }
    }
}
