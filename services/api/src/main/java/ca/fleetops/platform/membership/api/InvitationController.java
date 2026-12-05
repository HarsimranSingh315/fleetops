package ca.fleetops.platform.membership.api;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import ca.fleetops.platform.membership.application.InvitationService;
import ca.fleetops.platform.membership.application.InvitationService.InvitationView;

/**
 * Invitations (ID-3a, PLT-04). Managing them needs an organization selected with the
 * {@code FleetOps-Organization} header and the owner or admin role there. Accepting needs only a signed-in
 * identity: the invited person usually has no FleetOps account yet. No response ever contains a token.
 */
@RestController
@RequestMapping("/api/v1/invitations")
public class InvitationController {

    public record InviteRequest(String email, List<String> roles) {
    }

    public record AcceptRequest(String token) {
    }

    public record Accepted(UUID organizationId) {
    }

    private final InvitationService invitations;

    public InvitationController(InvitationService invitations) {
        this.invitations = invitations;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public InvitationView invite(@RequestBody InviteRequest request) {
        return invitations.invite(request.email(), request.roles());
    }

    @GetMapping
    public List<InvitationView> list() {
        return invitations.list();
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable("id") UUID id) {
        invitations.revoke(id);
    }

    @PostMapping("/accept")
    public Accepted accept(@RequestBody AcceptRequest request, @AuthenticationPrincipal Jwt jwt) {
        return new Accepted(invitations.accept(request.token(), String.valueOf(jwt.getIssuer()), jwt.getSubject(),
                jwt.getTokenValue()));
    }
}
