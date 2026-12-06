package ca.fleetops.shared.idempotency;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** RFC 9457 answers for the idempotency contract (CR-14), with the contract's codes. */
@RestControllerAdvice
class IdempotencyProblemAdvice {

    @ExceptionHandler(IdempotencyProblem.class)
    ProblemDetail refused(IdempotencyProblem problem) {
        return switch (problem.kind()) {
            case KEY_REQUIRED -> problem(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED",
                    "Send a new Idempotency-Key header (a UUID v4) with this request.");
            case KEY_REUSED -> problem(HttpStatus.valueOf(422), "IDEMPOTENCY_KEY_REUSED",
                    "This Idempotency-Key was already used for a different request. Nothing was changed.");
            case IN_PROGRESS -> problem(HttpStatus.CONFLICT, "REQUEST_IN_PROGRESS",
                    "The same request is still running. Try again in a moment.");
        };
    }

    private static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(status.getReasonPhrase());
        problem.setProperty("code", code);
        return problem;
    }
}
