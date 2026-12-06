package ca.fleetops.platform.authorization;

import java.sql.SQLException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import ca.fleetops.platform.audit.Refusals;
import jakarta.servlet.http.HttpServletRequest;

/**
 * FND-14 (PLT-05): when the database refuses a write because the organization was suspended after the
 * early check (SQLSTATE FO423, V202612060900), the person gets the same clear answer as from the early
 * check. Any other database error is passed on unchanged.
 */
@RestControllerAdvice
class ReadOnlyOrganizationAdvice {

    private static final Logger LOG = LoggerFactory.getLogger(ReadOnlyOrganizationAdvice.class);
    static final String READ_ONLY_STATE = "FO423";

    @ExceptionHandler(DataAccessException.class)
    ProblemDetail readOnly(DataAccessException e, HttpServletRequest request) {
        if (!READ_ONLY_STATE.equals(sqlState(e))) {
            throw e;
        }
        Refusals.code(request, "organization-suspended");
        LOG.warn("Write refused by the database: organization not active");
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, AccessInterceptor.SUSPENDED);
        problem.setTitle("Forbidden");
        problem.setProperty("code", "organization-suspended");
        return problem;
    }

    static String sqlState(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }
}
