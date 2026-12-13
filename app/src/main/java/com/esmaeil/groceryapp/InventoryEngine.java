package com.esmaeil.groceryapp;

import java.math.BigInteger;

public class InventoryEngine {

    /**
     * يحسب متوسط التكلفة المرجح الجديد. transportShare هي حصة النقل لكل وحدة مشتراة،
     * وتُقرّب النتيجة إلى أقرب وحدة نقدية صغرى (والنصف إلى الأعلى).
     */
    public static long calculateNewWeightedAverage(long currentQuantity, long currentAverageCost,
                                                   long purchasedQuantity, long actualPurchasePrice,
                                                   long transportShare) {
        return calculateNewWeightedAverageScaled(
                Math.multiplyExact(currentQuantity, QuantityMath.SCALE), currentAverageCost,
                Math.multiplyExact(purchasedQuantity, QuantityMath.SCALE),
                actualPurchasePrice, transportShare);
    }

    /** Weighted average based on the canonical six-decimal base-unit quantity. */
    public static long calculateNewWeightedAverageScaled(long currentQuantityScaled,
                                                          long currentAverageCost,
                                                          long purchasedQuantityScaled,
                                                          long actualPurchasePrice,
                                                          long transportShare) {
        if (currentQuantityScaled < 0 || currentAverageCost < 0 || purchasedQuantityScaled <= 0
                || actualPurchasePrice < 0 || transportShare < 0) {
            throw new IllegalArgumentException("الكميات والتكاليف يجب أن تكون غير سالبة، وكمية الشراء موجبة");
        }

        BigInteger oldValue = BigInteger.valueOf(currentQuantityScaled)
                .multiply(BigInteger.valueOf(currentAverageCost));
        BigInteger landedUnitCost = BigInteger.valueOf(actualPurchasePrice)
                .add(BigInteger.valueOf(transportShare));
        BigInteger newValue = BigInteger.valueOf(purchasedQuantityScaled).multiply(landedUnitCost);
        BigInteger totalQuantity = BigInteger.valueOf(currentQuantityScaled)
                .add(BigInteger.valueOf(purchasedQuantityScaled));
        BigInteger[] quotientAndRemainder = oldValue.add(newValue).divideAndRemainder(totalQuantity);

        if (quotientAndRemainder[1].shiftLeft(1).compareTo(totalQuantity) >= 0) {
            quotientAndRemainder[0] = quotientAndRemainder[0].add(BigInteger.ONE);
        }
        BigInteger result = quotientAndRemainder[0];
        if (result.compareTo(BigInteger.valueOf(Long.MIN_VALUE)) < 0
                || result.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0) {
            throw new ArithmeticException("BigInteger out of long range");
        }
        return result.longValue();
    }

    /** Inventory carrying value rounded to the smallest currency unit. */
    public static long valueAtAverageCostScaled(long quantityScaled, long averageCost) {
        if (quantityScaled < 0 || averageCost < 0) {
            throw new IllegalArgumentException("الكمية والتكلفة يجب أن تكونا غير سالبتين");
        }
        BigInteger numerator = BigInteger.valueOf(quantityScaled)
                .multiply(BigInteger.valueOf(averageCost));
        BigInteger[] qr = numerator.divideAndRemainder(BigInteger.valueOf(QuantityMath.SCALE));
        if (qr[1].shiftLeft(1).compareTo(BigInteger.valueOf(QuantityMath.SCALE)) >= 0) {
            qr[0] = qr[0].add(BigInteger.ONE);
        }
        if (qr[0].compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0) {
            throw new ArithmeticException("قيمة المخزون تتجاوز النطاق المدعوم");
        }
        return qr[0].longValue();
    }
}
