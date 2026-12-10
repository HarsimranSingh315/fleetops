package ca.fleetops.documents.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import ca.fleetops.platform.audit.Refusals;
import jakarta.servlet.http.HttpServletRequest;

/**
 * A request over the multipart limit (spring.servlet.multipart, just over 20 MB) is refused before any
 * controller runs, so this answer is for every route; only the document upload takes files.
 */
@RestControllerAdvice
class UploadLimitAdvice {

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ProblemDetail tooLarge(MaxUploadSizeExceededException e, HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.valueOf(413), "The file is over 20 MB.");
        problem.setTitle("Content Too Large");
        problem.setProperty("code", "file-too-large");
        Refusals.code(request, "file-too-large");
        return problem;
    }
}
