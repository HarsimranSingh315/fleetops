package ca.fleetops.dispatch.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import ca.fleetops.dispatch.application.DispatchProblem;
import ca.fleetops.dispatch.domain.InvalidAssignment;
import ca.fleetops.dispatch.domain.InvalidEvent;
import ca.fleetops.dispatch.domain.InvalidOrder;
import ca.fleetops.platform.audit.Refusals;
import jakarta.servlet.http.HttpServletRequest;

/** RFC 9457 answers for the dispatch module (ADR-013). Fixed text only; nothing about other organizations. */
@RestControllerAdvice(assignableTypes = { OrderController.class, LoadController.class, ResourceController.class })
class DispatchProblemAdvice {

    @ExceptionHandler(DispatchProblem.class)
    ProblemDetail refused(DispatchProblem problem, HttpServletRequest request) {
        return recorded(request, switch (problem.kind()) {
            case ORGANIZATION_REQUIRED -> problem(HttpStatus.BAD_REQUEST, "organization-required", "Select an organization first.");
            case NOT_ALLOWED -> problem(HttpStatus.FORBIDDEN, "not-allowed", "You can't do this in this organization.");
            case NOT_FOUND -> problem(HttpStatus.NOT_FOUND, "not-found", "Not found.");
            case REFERENCE_TAKEN -> problem(HttpStatus.CONFLICT, "reference-taken",
                    "An order with this reference already exists. Use another reference.");
            case ALREADY_ASSIGNED -> problem(HttpStatus.CONFLICT, "already-assigned",
                    "This load already has a driver and a truck.");
            // The detail is built by FleetOps from this organization's own records (which load, which window).
            case RESOURCE_UNAVAILABLE -> problem(HttpStatus.CONFLICT, "resource-unavailable",
                    problem.detail() != null ? problem.detail() : "The driver or truck isn't free in that window.");
            case INVALID_TRANSITION -> problem(HttpStatus.CONFLICT, "invalid-transition",
                    problem.detail() != null ? problem.detail() : "This load's status doesn't allow that.");
            case NOT_ASSIGNED -> problem(HttpStatus.CONFLICT, "not-assigned", "Assign a driver and a truck before dispatching.");
            case EVENT_OUT_OF_ORDER -> problem(HttpStatus.CONFLICT, "event-out-of-order",
                    problem.detail() != null ? problem.detail() : "That isn't the next stop event.");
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

    @ExceptionHandler(InvalidAssignment.class)
    ProblemDetail invalid(InvalidAssignment invalid, HttpServletRequest request) {
        return recorded(request, switch (invalid.problem()) {
            case WINDOW -> problem(HttpStatus.BAD_REQUEST, "invalid-window",
                    "Enter a start and an end. The end must be after the start, at most 14 days later.");
            case TIME_SKIPPED -> problem(HttpStatus.BAD_REQUEST, "time-skipped",
                    "That time doesn't exist on that day because the clocks change. Pick another time.");
            case RESOURCE -> problem(HttpStatus.BAD_REQUEST, "invalid-resource", "Choose a driver and a truck from the list.");
        });
    }

    @ExceptionHandler(InvalidEvent.class)
    ProblemDetail invalid(InvalidEvent invalid, HttpServletRequest request) {
        return recorded(request, switch (invalid.problem()) {
            case TYPE -> problem(HttpStatus.BAD_REQUEST, "invalid-event", "The event must be \"arrived\" or \"departed\".");
            case TIME -> problem(HttpStatus.BAD_REQUEST, "invalid-time", "Enter the date and time it happened.");
            case TIME_SKIPPED -> problem(HttpStatus.BAD_REQUEST, "time-skipped",
                    "That time doesn't exist on that day because the clocks change. Pick another time.");
            case IN_FUTURE -> problem(HttpStatus.BAD_REQUEST, "time-in-future", "That time is in the future. Record events after they happen.");
            case BEFORE_PREVIOUS -> problem(HttpStatus.BAD_REQUEST, "time-before-previous",
                    "That time is earlier than this load's previous event.");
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
