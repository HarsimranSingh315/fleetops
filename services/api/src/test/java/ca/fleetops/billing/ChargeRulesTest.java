package ca.fleetops.billing;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import ca.fleetops.billing.domain.ChargeRules;
import ca.fleetops.billing.domain.ChargeRules.Evidence;

class ChargeRulesTest {
    @Test
    void FIN01_exactPriceAndEvidence() {
        check("0.13".equals(ChargeRules.price("0.125", "1.00").amount().toPlainString()));
        check("187.50".equals(ChargeRules.price("2.500", "75").amount().toPlainString()));
        check("999999999999.99".equals(ChargeRules.price(null, "999999999999.99").amount().toPlainString()));
        for (String bad : new String[] {"0", "-1", "0.001", "1e3", "NaN", "", "9999999999999"}) {
            invalid("1", bad, "invalid-charge");
        }
        invalid("0.001", "1.00", "invalid-charge");
        invalid("1.0001", "1", "invalid-charge");
        invalid("2", "999999999999.99", "amount-too-large");

        Instant start = Instant.parse("2026-12-12T12:00:00Z");
        Instant end = start.plusSeconds(600);
        UUID stop = UUID.randomUUID();
        UUID document = UUID.randomUUID();
        Evidence first = new Evidence(stop, start, end, "Receipt", document);
        Evidence adjacent = new Evidence(UUID.randomUUID(), end, end.plusSeconds(60), "different", null);
        check(!first.matches("detention", adjacent));
        check(first.matches("detention", new Evidence(null, end.minusSeconds(1), end, null, null)));
        check(first.matches("layover", new Evidence(stop, null, null, null, null)));
        check(!first.matches("toll", new Evidence(stop, null, null, null, null)));
        check(first.matches("toll", new Evidence(null, null, null, " receipt ", null)));
        check(first.matches("toll", new Evidence(null, null, null, null, document)));
    }

    private static void check(boolean condition) {
        if (!condition) {
            throw new AssertionError("Charge rule failed");
        }
    }

    private static void invalid(String count, String rate, String code) {
        try {
            ChargeRules.price(count, rate);
            throw new AssertionError("Invalid charge accepted");
        } catch (ChargeRules.Invalid expected) {
            check(code.equals(expected.getMessage()));
        }
    }
}
