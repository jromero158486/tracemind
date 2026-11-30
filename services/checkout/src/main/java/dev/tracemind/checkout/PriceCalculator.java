package dev.tracemind.checkout;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Order pricing. The promotion has a faulty variant (the "exception" scenario) and its corrected version. */
final class PriceCalculator {

    private static final BigDecimal THREE = BigDecimal.valueOf(3);

    private PriceCalculator() {
    }

    static long standardTotal(long unitCents, int quantity) {
        return Math.multiplyExact(unitCents, quantity);
    }

    /**
     * "One third off" promotion as originally written: {@link BigDecimal#divide(BigDecimal)} without a rounding mode
     * throws {@link ArithmeticException} whenever the exact quotient has a non-terminating expansion.
     */
    static long thirdOffTotalUnrounded(long unitCents, int quantity) {
        BigDecimal unit = BigDecimal.valueOf(unitCents);
        return unit.subtract(unit.divide(THREE)).multiply(BigDecimal.valueOf(quantity)).longValueExact();
    }

    /** The fix: round the discount to whole cents (banker's rounding). */
    static long thirdOffTotal(long unitCents, int quantity) {
        BigDecimal unit = BigDecimal.valueOf(unitCents);
        return unit.subtract(unit.divide(THREE, 0, RoundingMode.HALF_EVEN))
                .multiply(BigDecimal.valueOf(quantity)).longValueExact();
    }
}
