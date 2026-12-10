package ca.fleetops.documents.application;

/** A refusal from the documents module, answered as RFC 9457 problem details with a fixed code. */
public class DocumentProblem extends RuntimeException {

    public enum Kind {
        ORGANIZATION_REQUIRED,
        NOT_ALLOWED,
        NOT_FOUND,
        /** A POD is for a delivered load. */
        NOT_DELIVERED,
        /** The virus scan found something (DOC-02); nothing was stored. */
        BLOCKED,
        /** The virus scanner couldn't be reached; nothing was stored. */
        SCANNER_UNAVAILABLE
    }

    private final Kind kind;

    public DocumentProblem(Kind kind) {
        super(kind.name());
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
