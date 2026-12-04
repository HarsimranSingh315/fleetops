package ca.fleetops.platform.tenancy.domain;

import java.util.Objects;
import java.util.UUID;

/** The organization a piece of work runs for (PLT-01). Always comes from a verified membership (SEC-01). */
public record TenantId(UUID value) {

    public TenantId {
        Objects.requireNonNull(value, "tenant id");
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
