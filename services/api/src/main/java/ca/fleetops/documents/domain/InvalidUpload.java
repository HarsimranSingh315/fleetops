package ca.fleetops.documents.domain;

/** Why an uploaded file was refused before it was stored (DOC-01). The API answers 400 or 413 with a fixed code. */
public class InvalidUpload extends RuntimeException {

    public enum Problem {
        /** No file, or an empty one. */
        EMPTY,
        /** Over 20 MB. */
        TOO_LARGE,
        /** Not a PDF, JPEG or PNG by its content. */
        TYPE,
        /** A document type other than POD (this slice). */
        DOCUMENT_TYPE
    }

    private final Problem problem;

    public InvalidUpload(Problem problem) {
        super("Invalid upload: " + problem);
        this.problem = problem;
    }

    public Problem problem() {
        return problem;
    }
}
