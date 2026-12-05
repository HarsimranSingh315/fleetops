package ca.fleetops.platform.membership.application;

import java.util.Optional;

/**
 * Asks the identity provider for the signed-in person's email address, with the person's own access token
 * (OpenID Connect userinfo). Returns it only when the provider says it is <em>verified</em>; empty
 * otherwise. Throws {@link MembershipProblem} with {@code IDENTITY_UNAVAILABLE} when the provider can't
 * be reached.
 */
public interface VerifiedEmailLookup {

    record VerifiedPerson(String email, String name) {
    }

    Optional<VerifiedPerson> verifiedPerson(String accessToken);
}
