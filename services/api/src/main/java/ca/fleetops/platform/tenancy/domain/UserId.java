package ca.fleetops.platform.tenancy.domain;

import java.util.Objects;
import java.util.UUID;

/** The signed-in person (PLT-02). Set from the identity service once sign-in exists (FND-12). */
public record UserId(UUID value) {

    public UserId {
        Objects.requireNonNull(value, "user id");
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
