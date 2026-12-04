package ca.fleetops.platform.security;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import ca.fleetops.platform.tenancy.application.TenantAccessDenied;

/**
 * A membership revoked while a request is running is found when its next transaction starts (CR-28).
 * The answer is the same 404 as any other refusal; other transaction failures stay errors.
 */
@RestControllerAdvice
class TenantAccessDeniedAdvice {

    @ExceptionHandler(TenantAccessDenied.class)
    ProblemDetail denied() {
        return notFound();
    }

    @ExceptionHandler(TransactionException.class)
    ProblemDetail transaction(TransactionException e) {
        try {
            TenantAccessDenied.rethrowIfCause(e);
        } catch (TenantAccessDenied denied) {
            return notFound();
        }
        throw e;
    }

    private static ProblemDetail notFound() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Not found.");
        problem.setTitle("Not Found");
        return problem;
    }
}
