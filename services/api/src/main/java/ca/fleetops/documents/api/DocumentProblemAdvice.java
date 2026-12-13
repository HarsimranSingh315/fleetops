package ca.fleetops.documents.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import ca.fleetops.documents.application.DocumentProblem;
import ca.fleetops.documents.domain.InvalidUpload;
import ca.fleetops.platform.audit.Refusals;
import jakarta.servlet.http.HttpServletRequest;

/** RFC 9457 answers for the documents module (ADR-013). Fixed text only; never the file's name or content. */
@RestControllerAdvice(assignableTypes = DocumentController.class)
class DocumentProblemAdvice {

    @ExceptionHandler(DocumentProblem.class)
    ProblemDetail refused(DocumentProblem problem, HttpServletRequest request) {
        return recorded(request, switch (problem.kind()) {
            case ORGANIZATION_REQUIRED -> problem(HttpStatus.BAD_REQUEST, "organization-required", "Select an organization first.");
            case NOT_ALLOWED -> problem(HttpStatus.FORBIDDEN, "not-allowed", "You can't do this in this organization.");
            case NOT_FOUND -> problem(HttpStatus.NOT_FOUND, "not-found", "Not found.");
            case NOT_DELIVERED -> problem(HttpStatus.CONFLICT, "not-delivered",
                    "Add proof of delivery after the load is delivered.");
            case BLOCKED -> problem(HttpStatus.valueOf(422), "blocked-by-scan",
                    "The virus scan blocked this file. It wasn't saved. Ask the sender for a clean copy.");
            case SCANNER_UNAVAILABLE -> problem(HttpStatus.SERVICE_UNAVAILABLE, "scanner-unavailable",
                    "Files can't be checked for viruses right now, so nothing was saved. Try again in a few minutes.");
        });
    }

    @ExceptionHandler(InvalidUpload.class)
    ProblemDetail invalid(InvalidUpload invalid, HttpServletRequest request) {
        return recorded(request, switch (invalid.problem()) {
            case EMPTY -> problem(HttpStatus.BAD_REQUEST, "no-file", "Choose a file to upload.");
            case TOO_LARGE -> problem(HttpStatus.valueOf(413), "file-too-large", "The file is over 20 MB.");
            case TYPE -> problem(HttpStatus.BAD_REQUEST, "file-type", "Upload a PDF, JPEG or PNG file.");
            case DOCUMENT_TYPE -> problem(HttpStatus.BAD_REQUEST, "invalid-document-type", "documentType must be one this upload accepts: pod, bol, rate_confirmation, lumper_receipt, scale_ticket or other_receipt (receipts upload: rate_confirmation, lumper_receipt, scale_ticket or other_receipt).");
        });
    }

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
