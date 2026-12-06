package ca.fleetops.platform.membership.api;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import ca.fleetops.platform.authorization.Access;
import ca.fleetops.platform.authorization.AccessLevel;
import ca.fleetops.platform.authorization.Permission;
import ca.fleetops.platform.membership.application.InvitationService.InvitationView;
import ca.fleetops.platform.membership.application.InvitationService.LoginSetupResult;
import ca.fleetops.platform.membership.application.InvitationService.OpenInvitation;
import ca.fleetops.platform.membership.application.InvitationService;
import ca.fleetops.shared.idempotency.IdempotentCommands;

/**
 * Invitations (ID-3a, PLT-04). Managing them needs an organization selected with the
 * {@code FleetOps-Organization} header and the owner or admin role there. Accepting needs only a signed-in
 * identity: the invited person usually has no FleetOps account yet. Looking at an invitation and setting
 * up a login need no sign-in at all, only the token (ID-3b). No response ever contains a token.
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

    public record TokenRequest(String token) {
    }

    private final InvitationService invitations;
    private final IdempotentCommands commands;

    public InvitationController(InvitationService invitations, IdempotentCommands commands) {
        this.invitations = invitations;
        this.commands = commands;
    }

    /**
     * Idempotent (FND-11, CR-14): needs an {@code Idempotency-Key} header. A retry with the same key and
     * request gets the first answer again and creates nothing (no second invitation, no second email).
     */
    @PostMapping
    @Access(value = AccessLevel.PERMISSION, permission = Permission.INVITATIONS_MANAGE)
    public ResponseEntity<String> invite(@RequestBody InviteRequest request,
            @RequestHeader(value = IdempotentCommands.HEADER, required = false) String idempotencyKey) {
        return commands.run("invitation.create", idempotencyKey, request, Map.of(), HttpStatus.CREATED,
                () -> invitations.requireMayInvite(request.roles()),
                () -> invitations.invite(request.email(), request.roles()));
    }

    @GetMapping
    @Access(value = AccessLevel.PERMISSION, permission = Permission.INVITATIONS_MANAGE)
    public List<InvitationView> list() {
        return invitations.list();
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Access(value = AccessLevel.PERMISSION, permission = Permission.INVITATIONS_MANAGE)
    public void revoke(@PathVariable("id") UUID id) {
        invitations.revoke(id);
    }

    /** Needs no sign-in, only the token. POST, so the token never appears in a URL or a log line. */
    @PostMapping("/lookup")
    @Access(AccessLevel.PUBLIC)
    public OpenInvitation lookup(@RequestBody TokenRequest request) {
        return invitations.open(request.token());
    }

    /** Needs no sign-in, only the token. Returns a one-time set-password link, or "existing-login". */
    @PostMapping("/login-setup")
    @Access(AccessLevel.PUBLIC)
    public LoginSetupResult setUpLogin(@RequestBody TokenRequest request) {
        return invitations.setUpLogin(request.token());
    }

    @PostMapping("/accept")
    @Access(AccessLevel.IDENTITY)
    public Accepted accept(@RequestBody AcceptRequest request, @AuthenticationPrincipal Jwt jwt) {
        return new Accepted(invitations.accept(request.token(), String.valueOf(jwt.getIssuer()), jwt.getSubject(),
                jwt.getTokenValue()));
    }
}
