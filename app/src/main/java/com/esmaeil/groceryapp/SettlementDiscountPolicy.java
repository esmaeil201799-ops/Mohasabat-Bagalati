package com.esmaeil.groceryapp;

import java.math.BigInteger;

/** Fixed 2.5% customer full-settlement discount, rounded down to the currency's minor unit. */
final class SettlementDiscountPolicy {
    private static final BigInteger RATE_BASIS_POINTS = BigInteger.valueOf(250);
    private static final BigInteger BASIS_POINT_DENOMINATOR = BigInteger.valueOf(10000);

    private SettlementDiscountPolicy() {}

    static long calculate(long outstanding) {
        if (outstanding <= 0) return 0;
        return BigInteger.valueOf(outstanding)
                .multiply(RATE_BASIS_POINTS)
                .divide(BASIS_POINT_DENOMINATOR)
                .longValueExact();
    }
}
