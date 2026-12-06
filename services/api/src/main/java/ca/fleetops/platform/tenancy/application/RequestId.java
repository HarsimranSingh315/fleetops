package ca.fleetops.platform.tenancy.application;

import java.util.UUID;

import org.slf4j.MDC;

/**
 * The current request's ID (FND-16): set by the API's first filter, written to logs (MDC), the
 * {@value #HEADER} response header and, through each transaction's settings, to audit events
 * ({@code app.request_id}). Always a server-generated UUID; never taken from the request.
 */
public final class RequestId {

    public static final String MDC_KEY = "requestId";
    public static final String HEADER = "FleetOps-Request-Id";

    private RequestId() {
    }

    /** The current request ID as text, or "" outside a request. */
    public static String currentOrEmpty() {
        String value = MDC.get(MDC_KEY);
        if (value == null) {
            return "";
        }
        try {
            return UUID.fromString(value).toString();
        } catch (IllegalArgumentException e) {
            return "";
        }
    }
}
