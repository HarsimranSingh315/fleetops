package ca.fleetops.platform.membership.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import ca.fleetops.platform.audit.Refusals;
import ca.fleetops.platform.membership.application.MembershipProblem;
import jakarta.servlet.http.HttpServletRequest;

/**
 * RFC 9457 answers for invitation and membership refusals (ADR-013). Fixed text only: nothing about other
 * organizations, other people or why exactly an invitation can't be used.
 */
@RestControllerAdvice(assignableTypes = { InvitationController.class, MemberController.class })
class MembershipProblemAdvice {

    @ExceptionHandler(MembershipProblem.class)
    ProblemDetail refused(MembershipProblem problem, HttpServletRequest request) {
        ProblemDetail answer = answer(problem);
        // FND-16: the refusal audit records the code the person got (RefusalAuditFilter).
        if (answer.getProperties() != null && answer.getProperties().get("code") instanceof String code) {
            Refusals.code(request, code);
        }
        return answer;
    }

    private static ProblemDetail answer(MembershipProblem problem) {
        return switch (problem.kind()) {
            case ORGANIZATION_REQUIRED -> problem(HttpStatus.BAD_REQUEST, "organization-required",
                    "Select an organization first.");
            case INVALID_REQUEST -> problem(HttpStatus.BAD_REQUEST, "invalid-request",
                    "Check the email address and roles.");
            case NOT_ALLOWED -> problem(HttpStatus.FORBIDDEN, "not-allowed", "You can't do this in this organization.");
            case ORGANIZATION_SUSPENDED -> problem(HttpStatus.FORBIDDEN, "organization-suspended",
                    "This organization is suspended. You can sign in and view, but not change anything. Contact FleetOps.");
            case OWN_ROLES -> problem(HttpStatus.FORBIDDEN, "own-roles", "You can't change your own roles.");
            case EMAIL_NOT_VERIFIED -> problem(HttpStatus.FORBIDDEN, "email-not-verified",
                    "Verify your email address, then open the invitation again.");
            case NOT_FOUND -> problem(HttpStatus.NOT_FOUND, "not-found", "Not found.");
            case INVITATION_NOT_VALID -> problem(HttpStatus.NOT_FOUND, "invitation-not-valid",
                    "This invitation can't be used. Ask for a new one.");
            case EMAIL_IN_USE -> problem(HttpStatus.CONFLICT, "email-in-use",
                    "This email address already belongs to another FleetOps account. Ask your administrator.");
            case ALREADY_MEMBER -> problem(HttpStatus.CONFLICT, "already-member", "This person is already a member.");
            case LAST_OWNER -> problem(HttpStatus.CONFLICT, "last-owner",
                    "An organization must keep at least one owner. Give someone else the owner role first.");
            case DELIVERY_UNAVAILABLE -> problem(HttpStatus.SERVICE_UNAVAILABLE, "delivery-unavailable",
                    "Invitations can't be sent right now.");
            case IDENTITY_UNAVAILABLE -> problem(HttpStatus.SERVICE_UNAVAILABLE, "identity-unavailable",
                    "Your email address can't be checked right now. Try again in a minute.");
            case LOGIN_SETUP_UNAVAILABLE -> problem(HttpStatus.SERVICE_UNAVAILABLE, "login-setup-unavailable",
                    "A login can't be set up right now. If you already have a FleetOps login, sign in instead.");
        };
    }

    private static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(status.getReasonPhrase());
        problem.setProperty("code", code);
        return problem;
    }
}
