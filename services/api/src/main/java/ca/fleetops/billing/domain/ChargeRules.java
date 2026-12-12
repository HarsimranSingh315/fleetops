package ca.fleetops.billing.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** ADR-0023. Validate the lexical precision before PostgreSQL converts anything. */
public final class ChargeRules {
    private static final Pattern QUANTITY = Pattern.compile("[0-9]{1,9}(\\.[0-9]{1,3})?");
    private static final Pattern UNIT = Pattern.compile("[0-9]{1,12}(\\.[0-9]{1,2})?");
    private static final Set<String> TYPES = Set.of("line_haul", "fuel_surcharge", "detention", "layover",
            "lumper", "extra_stop", "tonu", "toll", "driver_assistance", "redelivery", "other");
    private static final Set<String> STOP_TYPES = Set.of("detention", "layover", "lumper", "extra_stop");

    private ChargeRules() {
    }

    public static final class Invalid extends RuntimeException {
        public Invalid(String code) {
            super(code);
        }
    }

    public record Price(BigDecimal quantity, BigDecimal unit, BigDecimal amount) {
    }

    public static Price price(String quantity, String unit) {
        String raw = quantity == null ? "1" : quantity;
        if (!QUANTITY.matcher(raw).matches() || unit == null || !UNIT.matcher(unit).matches()) {
            throw new Invalid("invalid-charge");
        }
        BigDecimal count = new BigDecimal(raw);
        BigDecimal rate = new BigDecimal(unit);
        BigDecimal result = count.multiply(rate).setScale(2, RoundingMode.HALF_UP);
        if (result.signum() <= 0) {
            throw new Invalid("invalid-charge");
        }
        if (result.precision() > 14) {
            throw new Invalid("amount-too-large");
        }
        return new Price(count, rate, result);
    }

    /** Compare only active charges of the same load and type. Amount alone is insufficient. */
    public record Evidence(UUID stopId, Instant start, Instant end, String reference, UUID documentId) {
        public void validate(String type) {
            if (type == null || !TYPES.contains(type) || (start == null) != (end == null)
                    || (start != null && !start.isBefore(end))
                    || (reference != null && (reference.isBlank() || reference.length() > 120))) {
                throw new Invalid("invalid-charge");
            }
        }

        public boolean matches(String type, Evidence other) {
            if (documentId != null && documentId.equals(other.documentId)) {
                return true;
            }
            if (reference != null && other.reference != null && reference.strip().equalsIgnoreCase(other.reference.strip())) {
                return true;
            }
            if (STOP_TYPES.contains(type) && stopId != null && stopId.equals(other.stopId)) {
                return true;
            }
            return ("detention".equals(type) || "layover".equals(type)) && start != null && other.start != null
                    && start.isBefore(other.end) && other.start.isBefore(end);
        }
    }
}
