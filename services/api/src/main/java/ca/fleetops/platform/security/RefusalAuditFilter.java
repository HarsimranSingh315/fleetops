package ca.fleetops.platform.security;

import java.io.IOException;
import java.util.Set;
import java.util.UUID;

import org.springframework.web.filter.OncePerRequestFilter;

import ca.fleetops.platform.audit.AuditLog;
import ca.fleetops.platform.audit.Refusals;
import ca.fleetops.platform.authorization.AccessInventory;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Records refused writes (FND-16, SEC-08; founder decision and clarification 1 on #20). Runs around
 * {@link TenantRequestFilter}, so every refusal is seen: by the membership gate, the access rules, the
 * suspended-organization check, a service or the database. Only {@code POST}, {@code PUT},
 * {@code PATCH} and {@code DELETE} answered 403 or 404 for a signed-in FleetOps person are recorded,
 * using only what the server set: the person, the organization if the membership check passed, the
 * endpoint pattern (never the full address) and the refusal code. The person's answer is never changed.
 */
final class RefusalAuditFilter extends OncePerRequestFilter {

    private static final Set<String> WRITES = Set.of("POST", "PUT", "PATCH", "DELETE");

    private final AuditLog audit;
    private final AccessInventory inventory;

    RefusalAuditFilter(AuditLog audit, AccessInventory inventory) {
        this.audit = audit;
        this.inventory = inventory;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        chain.doFilter(request, response);
        int status = response.getStatus();
        if (!WRITES.contains(request.getMethod()) || (status != 403 && status != 404)
                || !(request.getAttribute(Refusals.ACTOR) instanceof UUID actor)) {
            return;
        }
        UUID organization = request.getAttribute(Refusals.ORGANIZATION) instanceof UUID verified ? verified : null;
        String code = request.getAttribute(Refusals.CODE) instanceof String c ? c : (status == 403 ? "forbidden" : "not-found");
        String endpoint = request.getMethod() + " "
                + inventory.patternFor(request.getMethod(), request.getRequestURI()).orElse("unmatched");
        audit.refusal(actor, organization, endpoint, code);
    }
}
