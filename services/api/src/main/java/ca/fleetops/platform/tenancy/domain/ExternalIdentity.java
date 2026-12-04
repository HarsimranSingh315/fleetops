package ca.fleetops.platform.tenancy.domain;

import java.util.Objects;

/**
 * Who the identity provider says the caller is: the issuer and subject of a validated access token
 * (ADR-0005). The only key used to find a FleetOps user; accounts are never matched by email.
 */
public record ExternalIdentity(String issuer, String subject) {

    public ExternalIdentity {
        Objects.requireNonNull(issuer, "issuer");
        Objects.requireNonNull(subject, "subject");
        if (issuer.isBlank() || subject.isBlank()) {
            throw new IllegalArgumentException("issuer and subject must not be blank");
        }
    }
}
