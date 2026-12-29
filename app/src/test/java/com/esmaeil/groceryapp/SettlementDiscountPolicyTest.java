package com.esmaeil.groceryapp;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class SettlementDiscountPolicyTest {
    @Test public void calculatesTwoPointFivePercentForFullSettlement() {
        assertEquals(2500L, SettlementDiscountPolicy.calculate(100000L));
    }

    @Test public void roundsDownToSmallestCurrencyUnit() {
        assertEquals(2L, SettlementDiscountPolicy.calculate(99L));
        assertEquals(0L, SettlementDiscountPolicy.calculate(1L));
    }

    @Test public void rejectsNoPositiveDiscountForEmptyOrNegativeBalance() {
        assertEquals(0L, SettlementDiscountPolicy.calculate(0L));
        assertEquals(0L, SettlementDiscountPolicy.calculate(-100L));
    }

    @Test public void handlesLargeBalancesWithoutIntermediateOverflow() {
        assertEquals(230584300921369395L,
                SettlementDiscountPolicy.calculate(Long.MAX_VALUE));
    }
    @Test public void discountRoundsDownAtSmallBalanceBoundaries() {
        assertEquals(0L, SettlementDiscountPolicy.calculate(39L));
        assertEquals(1L, SettlementDiscountPolicy.calculate(40L));
        assertEquals(24L, SettlementDiscountPolicy.calculate(999L));
        assertEquals(25L, SettlementDiscountPolicy.calculate(1000L));
    }
}
