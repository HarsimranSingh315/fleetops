package ca.fleetops.billing.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * The money rules for one charge line (ADR-0023 §9, founder decisions 12 Dec 2026). Exact decimals only, never
 * floating point. Quantity: more than 0, at most 3 decimal places, at most 999,999,999.999. Unit amount: more than 0,
 * at most 2 decimal places, at most 999,999,999,999.99. Amount = quantity x unit amount, rounded half-up to the cent
 * <b>once</b>. Refused, never rounded: too many decimal places, zero or negative values, a calculation that rounds to
 * zero, and an amount too large to store. Trailing zeros don't count ("2.500" is 2.5).
 */
public final class ChargeAmount {

    private static final BigDecimal MAX_QUANTITY = new BigDecimal("999999999.999");
    private static final BigDecimal MAX_MONEY = new BigDecimal("999999999999.99");

    /** Why the numbers were refused; {@code field} is quantity, unitAmount or amount. */
    public static class Invalid extends RuntimeException {
        private final String field;
        private final String code;

        Invalid(String field, String code) {
            super(field + ": " + code);
            this.field = field;
            this.code = code;
        }

        public String field() {
            return field;
        }

        public String code() {
            return code;
        }
    }

    public record Result(BigDecimal quantity, BigDecimal unitAmount, BigDecimal amount) {
    }

    private ChargeAmount() {
    }

    public static Result of(BigDecimal quantity, BigDecimal unitAmount) {
        BigDecimal q = exact("quantity", quantity, 3, MAX_QUANTITY);
        BigDecimal u = exact("unitAmount", unitAmount, 2, MAX_MONEY);
        BigDecimal amount = q.multiply(u).setScale(2, RoundingMode.HALF_UP);
        if (amount.signum() == 0) {
            throw new Invalid("amount", "rounds-to-zero");
        }
        if (amount.compareTo(MAX_MONEY) > 0) {
            throw new Invalid("amount", "too-large");
        }
        return new Result(q.setScale(3), u.setScale(2), amount);
    }

    private static BigDecimal exact(String field, BigDecimal value, int places, BigDecimal max) {
        if (value == null) {
            throw new Invalid(field, "required");
        }
        if (value.signum() <= 0) {
            throw new Invalid(field, "must-be-positive");
        }
        BigDecimal plain = value.stripTrailingZeros();
        if (plain.scale() > places) {
            throw new Invalid(field, "too-many-decimal-places");
        }
        if (plain.compareTo(max) > 0) {
            throw new Invalid(field, "too-large");
        }
        return plain.scale() < 0 ? plain.setScale(0) : plain;
    }
}
