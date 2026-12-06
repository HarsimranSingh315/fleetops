package ca.fleetops.platform.audit;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Request attributes the server sets (never the client) so a refused write can be audited from trusted
 * context only (FND-16, founder clarification 1 on #20): the person from the verified token, the
 * organization only after the membership check passed, and the refusal code that was answered.
 */
public final class Refusals {

    public static final String ACTOR = "fleetops.audit.actor";
    public static final String ORGANIZATION = "fleetops.audit.verified-organization";
    public static final String CODE = "fleetops.audit.refusal-code";

    private Refusals() {
    }

    public static void code(HttpServletRequest request, String code) {
        if (request != null) {
            request.setAttribute(CODE, code);
        }
    }
}
