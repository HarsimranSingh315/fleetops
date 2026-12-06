package ca.fleetops.shared.idempotency;

/** A request the idempotency contract (CR-14) refuses. Nothing was changed. */
public class IdempotencyProblem extends RuntimeException {

    public enum Kind {
        /** 400: the {@code Idempotency-Key} header is missing or not a UUID v4. */
        KEY_REQUIRED,
        /** 422: the key was already used with a different request. */
        KEY_REUSED,
        /** 409: another request with this key is still running after 5 s. */
        IN_PROGRESS
    }

    private final Kind kind;

    public IdempotencyProblem(Kind kind) {
        super(kind.name(), null, false, false);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
