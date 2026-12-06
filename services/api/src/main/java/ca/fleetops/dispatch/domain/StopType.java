package ca.fleetops.dispatch.domain;

/** What happens at a stop (ADR-0009). Border stops wait for the cross-border validation (XB-01). */
public enum StopType {
    PICKUP("pickup"),
    DELIVERY("delivery");

    private final String code;

    StopType(String code) {
        this.code = code;
    }

    /** As stored in the database and sent in the API. */
    public String code() {
        return code;
    }

    /** The type for {@code code}, or null when unknown. */
    public static StopType fromCode(String code) {
        for (StopType type : values()) {
            if (type.code.equals(code)) {
                return type;
            }
        }
        return null;
    }
}
