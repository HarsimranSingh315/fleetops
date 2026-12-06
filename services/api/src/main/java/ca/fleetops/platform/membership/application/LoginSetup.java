package ca.fleetops.platform.membership.application;

import java.util.Optional;

/**
 * Prepares a login for an invited person at the identity provider (ID-3b; Auth0 in production).
 * <ul>
 *   <li>No login yet for that email: creates one with a random, never-shown password and returns a
 *       one-time link where the person sets their own password (valid 1 hour). Setting it also marks the
 *       email as verified.</li>
 *   <li>A login already exists and has been used: returns empty; the person signs in instead.</li>
 * </ul>
 * Throws {@link MembershipProblem} with {@code LOGIN_SETUP_UNAVAILABLE} when not configured or failing.
 * The link is a secret for that person: it is returned only to them and never logged.
 */
public interface LoginSetup {

    Optional<String> setPasswordLink(String email);
}
