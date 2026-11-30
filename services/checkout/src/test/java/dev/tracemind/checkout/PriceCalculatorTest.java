package dev.tracemind.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class PriceCalculatorTest {

    @Test
    void unroundedPromotionThrowsForPricesNotDivisibleByThree() {
        assertThatThrownBy(() -> PriceCalculator.thirdOffTotalUnrounded(2999, 2))
                .isInstanceOf(ArithmeticException.class)
                .hasMessageContaining("Non-terminating decimal expansion");
        assertThat(PriceCalculator.thirdOffTotalUnrounded(18900, 2)).isEqualTo(25200);
    }

    @Test
    void fixedPromotionRoundsTheDiscountToWholeCents() {
        assertThat(PriceCalculator.thirdOffTotal(2999, 2)).isEqualTo(2 * (2999 - 1000));
        assertThat(PriceCalculator.thirdOffTotal(18900, 2)).isEqualTo(PriceCalculator.thirdOffTotalUnrounded(18900, 2));
        assertThat(PriceCalculator.standardTotal(2999, 2)).isEqualTo(5998);
    }
}
