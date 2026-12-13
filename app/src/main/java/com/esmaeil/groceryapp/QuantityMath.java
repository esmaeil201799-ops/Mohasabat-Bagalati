package com.esmaeil.groceryapp;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;

/** Canonical six-decimal quantity arithmetic. Stock quantities are always base units. */
public final class QuantityMath {
    public static final long SCALE = 1_000_000L;

    private QuantityMath() {}

    public static long toScaled(BigDecimal value) {
        if (value == null || value.signum() < 0) {
            throw new IllegalArgumentException("الكمية يجب أن تكون غير سالبة");
        }
        return value.multiply(BigDecimal.valueOf(SCALE))
                .setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    public static BigDecimal fromScaled(long value) {
        return BigDecimal.valueOf(value).divide(BigDecimal.valueOf(SCALE), 6,
                RoundingMode.UNNECESSARY);
    }

    /** Compatibility projection only; never use this value for stock sufficiency checks. */
    public static long wholeUnitsFloor(long quantityScaled) {
        if (quantityScaled < 0) {
            throw new IllegalArgumentException("الكمية يجب أن تكون غير سالبة");
        }
        return quantityScaled / SCALE;
    }

    /** Converts an entered-unit quantity into the immutable base-unit snapshot. */
    public static long convertToBase(long enteredScaled, long factorScaled) {
        if (enteredScaled < 0 || factorScaled <= 0) {
            throw new IllegalArgumentException("الكمية ومعامل التحويل غير صالحين");
        }
        return BigDecimal.valueOf(enteredScaled).multiply(BigDecimal.valueOf(factorScaled))
                .divide(BigDecimal.valueOf(SCALE), 0, RoundingMode.HALF_UP)
                .longValueExact();
    }

    /** Money amount for a base-unit quantity, rounded half-up to the smallest currency unit. */
    public static long moneyForQuantity(long unitPrice, long quantityScaled) {
        if (unitPrice < 0 || quantityScaled < 0) {
            throw new IllegalArgumentException("السعر والكمية يجب أن يكونا غير سالبين");
        }
        BigInteger numerator = BigInteger.valueOf(unitPrice)
                .multiply(BigInteger.valueOf(quantityScaled));
        BigInteger[] qr = numerator.divideAndRemainder(BigInteger.valueOf(SCALE));
        if (qr[1].shiftLeft(1).compareTo(BigInteger.valueOf(SCALE)) >= 0) {
            qr[0] = qr[0].add(BigInteger.ONE);
        }
        return checkedLong(qr[0]);
    }

    /** Exact scaled addition/subtraction helpers prevent wraparound in stock calculations. */
    public static long addStock(long availableScaled, long addedScaled) {
        if (availableScaled < 0 || addedScaled <= 0) {
            throw new IllegalArgumentException("رصيد المخزون والإضافة غير صالحين");
        }
        return Math.addExact(availableScaled, addedScaled);
    }

    public static long subtractStock(long availableScaled, long requestedScaled) {
        if (availableScaled < 0 || requestedScaled <= 0 || requestedScaled > availableScaled) {
            throw new IllegalStateException("الكمية المطلوبة تتجاوز المخزون المتاح");
        }
        return Math.subtractExact(availableScaled, requestedScaled);
    }

    private static long checkedLong(BigInteger value) {
        if (value.compareTo(BigInteger.valueOf(Long.MIN_VALUE)) < 0
                || value.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0) {
            throw new ArithmeticException("قيمة الكمية تتجاوز نطاق long");
        }
        return value.longValue();
    }

}
        if (value.compareTo(BigInteger.valueOf(Long.MIN_VALUE)) < 0
                || value.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0) {
            throw new ArithmeticException("قيمة الكمية تتجاوز نطاق long");
        }
        return value.longValue();
    }
