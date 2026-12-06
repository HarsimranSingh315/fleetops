package ca.fleetops.dispatch.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import ca.fleetops.dispatch.application.DispatchProblem;
import ca.fleetops.dispatch.domain.InvalidOrder;
import ca.fleetops.platform.audit.Refusals;
import jakarta.servlet.http.HttpServletRequest;

/** RFC 9457 answers for the dispatch module (ADR-013). Fixed text only; nothing about other organizations. */
@RestControllerAdvice(assignableTypes = { OrderController.class, LoadController.class })
class DispatchProblemAdvice {

    @ExceptionHandler(DispatchProblem.class)
    ProblemDetail refused(DispatchProblem problem, HttpServletRequest request) {
        return recorded(request, switch (problem.kind()) {
            case ORGANIZATION_REQUIRED -> problem(HttpStatus.BAD_REQUEST, "organization-required", "Select an organization first.");
            case NOT_ALLOWED -> problem(HttpStatus.FORBIDDEN, "not-allowed", "You can't do this in this organization.");
            case NOT_FOUND -> problem(HttpStatus.NOT_FOUND, "not-found", "Not found.");
            case REFERENCE_TAKEN -> problem(HttpStatus.CONFLICT, "reference-taken",
                    "An order with this reference already exists. Use another reference.");
        });
    }

    @ExceptionHandler(InvalidOrder.class)
    ProblemDetail invalid(InvalidOrder invalid, HttpServletRequest request) {
        return recorded(request, switch (invalid.problem()) {
            case REFERENCE -> problem(HttpStatus.BAD_REQUEST, "invalid-reference",
                    "Enter an order reference of 1 to 40 characters.");
            case STOPS -> problem(HttpStatus.BAD_REQUEST, "invalid-stops",
                    "A load needs 2 to 20 stops: the first a pickup, the last a delivery.");
            case LOCATION -> problem(HttpStatus.BAD_REQUEST, "invalid-location",
                    "Enter a location of 1 to 80 characters for every stop.");
        });
    }

    /** FND-16: the refusal audit records the code the person got (RefusalAuditFilter). */
    private static ProblemDetail recorded(HttpServletRequest request, ProblemDetail answer) {
        if (answer.getProperties() != null && answer.getProperties().get("code") instanceof String code) {
            Refusals.code(request, code);
        }
        return answer;
    }

    private static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(status.getReasonPhrase());
        problem.setProperty("code", code);
        return problem;
    }
}
