package ca.fleetops.platform.security;

import java.io.IOException;

import jakarta.servlet.http.HttpServletResponse;

/**
 * RFC 9457 problem responses written before Spring MVC runs (ADR-013). The bodies are fixed text: they
 * never say why access failed (bad token, unknown organization or someone else's), so they reveal nothing.
 */
final class ProblemResponses {

    private ProblemResponses() {
    }

    static void unauthorized(HttpServletResponse response) throws IOException {
        response.setHeader("WWW-Authenticate", "Bearer");
        write(response, 401, "Unauthorized", "Sign in again.");
    }

    static void forbidden(HttpServletResponse response) throws IOException {
        write(response, 403, "Forbidden", "You don't have access to this.");
    }

    static void notFound(HttpServletResponse response) throws IOException {
        write(response, 404, "Not Found", "Not found.");
    }

    private static void write(HttpServletResponse response, int status, String title, String detail) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.resetBuffer();
        response.setStatus(status);
        response.setContentType("application/problem+json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"type\":\"about:blank\",\"title\":\"" + title + "\",\"status\":" + status
                + ",\"detail\":\"" + detail + "\"}");
        response.flushBuffer();
    }
}
