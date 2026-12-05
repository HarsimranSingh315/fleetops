package ca.fleetops.platform.membership.application;

import java.time.Instant;
import java.util.List;

/**
 * Sends an invitation to the invited person (ID-3b adds email through SMTP). The token is passed only here
 * and must never be logged or stored. If sending fails, implementations throw
 * {@link MembershipProblem} with {@code DELIVERY_UNAVAILABLE}; the invitation is then not saved.
 */
public interface InvitationDelivery {

    record Invitation(String email, String organizationName, String invitedBy, List<String> roles, String token,
            Instant expiresAt) {

        @Override
        public String toString() {
            // Never print the token.
            return "Invitation[email=" + email + ", organization=" + organizationName + ", roles=" + roles + "]";
        }
    }

    void send(Invitation invitation);
}
