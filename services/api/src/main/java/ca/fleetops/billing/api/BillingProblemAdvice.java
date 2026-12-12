package ca.fleetops.billing.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import ca.fleetops.billing.application.BillingProblem;
import ca.fleetops.platform.audit.Refusals;
import jakarta.servlet.http.HttpServletRequest;

/** RFC 9457 answers for the billing module. Fixed text only. */
@RestControllerAdvice(assignableTypes = BillingController.class)
class BillingProblemAdvice {

    @ExceptionHandler(BillingProblem.class)
    ProblemDetail refused(BillingProblem problem, HttpServletRequest request) {
        ProblemDetail answer = switch (problem.kind()) {
            case ORGANIZATION_REQUIRED -> problem(HttpStatus.BAD_REQUEST, "organization-required", "Select an organization first.");
            case NOT_ALLOWED -> problem(HttpStatus.FORBIDDEN, "not-allowed", "You can't see billing in this organization.");
            case INVALID_PAGE -> problem(HttpStatus.BAD_REQUEST, "invalid-page", "Page must be 0 or more, and size 1 to 200.");
        };
        Refusals.code(request, (String) answer.getProperties().get("code"));
        return answer;
    }

    private static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(status.getReasonPhrase());
        problem.setProperty("code", code);
        return problem;
    }
}
