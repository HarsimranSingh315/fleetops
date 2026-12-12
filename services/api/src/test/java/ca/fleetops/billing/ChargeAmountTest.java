package ca.fleetops.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

import ca.fleetops.billing.domain.ChargeAmount;

/** WF-04 A3a (#122; FIN-01): exact money for one charge line, one rounding step, refusals instead of silent rounding. */
class ChargeAmountTest {

    private static ChargeAmount.Result of(String quantity, String unit) {
        return ChargeAmount.of(new BigDecimal(quantity), new BigDecimal(unit));
    }

    private static String refusal(String quantity, String unit) {
        try {
            of(quantity, unit);
            return "accepted";
        } catch (ChargeAmount.Invalid e) {
            return e.field() + ":" + e.code();
        }
    }

    @Test
    void FIN01_quantityTimesUnitIsRoundedHalfUpOnce() {
        assertThat(of("0.125", "1.00").amount()).isEqualByComparingTo("0.13");
        assertThat(of("0.005", "1").amount()).isEqualByComparingTo("0.01");
        assertThat(of("2.5", "75").amount()).isEqualByComparingTo("187.50");
        assertThat(of("2.5", "75").amount().scale()).isEqualTo(2);
        // Rounded once on the product, not on the parts: 1.333 x 0.03 = 0.03999 -> 0.04.
        assertThat(of("1.333", "0.03").amount()).isEqualByComparingTo("0.04");
    }

    @Test
    void FIN01_fractionalQuantitiesAreExact() {
        assertThat(of("2.25", "75").amount()).isEqualByComparingTo("168.75");
        assertThat(of("2.500", "75.0").quantity()).isEqualByComparingTo("2.5"); // trailing zeros don't count
        assertThat(of("0.333", "3.00").amount()).isEqualByComparingTo("1.00"); // 0.999 -> 1.00
    }

    @Test
    void FIN01_tooManyDecimalPlacesAreRefusedNotRounded() {
        assertThat(refusal("1.2345", "10")).isEqualTo("quantity:too-many-decimal-places");
        assertThat(refusal("1", "10.005")).isEqualTo("unitAmount:too-many-decimal-places");
    }

    @Test
    void FIN01_zeroNegativeAndRoundingToZeroAreRefused() {
        assertThat(refusal("0", "1")).isEqualTo("quantity:must-be-positive");
        assertThat(refusal("1", "-5")).isEqualTo("unitAmount:must-be-positive");
        assertThat(refusal("1", "0.00")).isEqualTo("unitAmount:must-be-positive");
        assertThat(refusal("0.001", "0.01")).isEqualTo("amount:rounds-to-zero");
        assertThatThrownBy(() -> ChargeAmount.of(null, BigDecimal.ONE)).isInstanceOf(ChargeAmount.Invalid.class);
    }

    @Test
    void FIN01_anAmountThatDoesNotFitIsRefused() {
        assertThat(refusal("1000000000", "1")).isEqualTo("quantity:too-large");
        assertThat(refusal("1", "1000000000000")).isEqualTo("unitAmount:too-large");
        assertThat(refusal("999999999.999", "999999999999.99")).isEqualTo("amount:too-large");
        assertThat(of("1", "999999999999.99").amount()).isEqualByComparingTo("999999999999.99");
    }
}
