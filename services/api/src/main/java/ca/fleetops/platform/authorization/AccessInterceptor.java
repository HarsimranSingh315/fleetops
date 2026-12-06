package ca.fleetops.platform.authorization;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import ca.fleetops.platform.audit.Refusals;
import ca.fleetops.platform.tenancy.application.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Applies {@link Access} before any FleetOps controller runs (ID-4, SEC-07). This is the early check; the
 * service that writes checks the caller's current permissions again inside its own transaction, where a
 * concurrent role change can't slip in (role changes lock the membership row, which every request of that
 * member holds; V202612052200).
 */
@Component
public class AccessInterceptor implements HandlerInterceptor {

    private static final Logger LOG = LoggerFactory.getLogger(AccessInterceptor.class);
    private static final Set<String> WRITES = Set.of("POST", "PUT", "PATCH", "DELETE");
    static final String SUSPENDED = "This organization is suspended. You can sign in and view, but not change anything. Contact FleetOps.";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public AccessInterceptor(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws IOException {
        if (!(handler instanceof HandlerMethod method) || !method.getBeanType().getName().startsWith(AccessInventory.OWN_PACKAGE)) {
            return true;
        }
        Access access = method.getMethodAnnotation(Access.class);
        if (access == null) {
            // Can't happen: AccessInventory refuses to start. Deny anyway.
            return refuse(request, response, 403, "not-allowed", "You can't do this.");
        }
        TenantContext.Current current = TenantContext.current();
        // FND-14 (PLT-05): a suspended organization is read only. Every write in it is refused here, before
        // the controller; the database refuses it again (V202612060900) if a suspension lands in between.
        if (current.organization().isPresent() && current.user().isPresent() && WRITES.contains(request.getMethod())) {
            List<String> found = transactions.execute(s -> jdbc.queryForList(
                    "SELECT status FROM fleetops.organization WHERE id = ?", String.class, current.organization().get().value()));
            String status = found == null || found.isEmpty() ? null : found.get(0);
            if (status != null && !"active".equals(status)) {
                LOG.warn("Write refused: organization {} is {} ({} {})", current.organization().get().value(), status,
                        request.getMethod(), request.getRequestURI());
                return refuse(request, response, 403, "organization-suspended", SUSPENDED);
            }
        }
        return switch (access.value()) {
            case PUBLIC, IDENTITY -> true;
            case ACCOUNT -> current.user().isPresent() || refuse(request, response, 403, "not-allowed", "You can't do this.");
            case PERMISSION -> {
                if (current.user().isEmpty()) {
                    yield refuse(request, response, 403, "not-allowed", "You can't do this.");
                }
                if (current.organization().isEmpty()) {
                    yield refuse(request, response, 400, "organization-required", "Select an organization first.");
                }
                List<String> roles = transactions.execute(status -> currentRoles(current.user().get().value()));
                yield RolePermissions.allows(roles, access.permission()[0])
                        || refuse(request, response, 403, "not-allowed", "You can't do this in this organization.");
            }
        };
    }

    /** The person's current roles in the selected organization (row-level security limits it). */
    private List<String> currentRoles(UUID user) {
        return jdbc.queryForList("""
                SELECT r.role FROM fleetops.membership m
                JOIN fleetops.membership_role r ON r.organization_id = m.organization_id AND r.membership_id = m.id
                WHERE m.user_id = ? AND m.status = 'active'""", String.class, user);
    }

    private static boolean refuse(HttpServletRequest request, HttpServletResponse response, int status, String code,
            String detail) throws IOException {
        Refusals.code(request, code);
        response.setStatus(status);
        response.setContentType("application/problem+json");
        String title = status == 400 ? "Bad Request" : "Forbidden";
        response.getWriter().write("{\"type\":\"about:blank\",\"title\":\"" + title + "\",\"status\":" + status
                + ",\"detail\":\"" + detail + "\",\"code\":\"" + code + "\"}");
        return false;
    }
}
