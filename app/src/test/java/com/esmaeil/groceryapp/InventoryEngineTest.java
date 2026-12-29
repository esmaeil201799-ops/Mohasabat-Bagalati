package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class InventoryEngineTest {

    @Test
    public void calculatesWeightedAverageIncludingPerUnitTransport() {
        assertEquals(137L, InventoryEngine.calculateNewWeightedAverage(10, 100, 5, 200, 10));
    }

    @Test
    public void roundsHalfUpToSmallestCurrencyUnit() {
        assertEquals(2L, InventoryEngine.calculateNewWeightedAverage(1, 1, 1, 2, 0));
    }

    @Test
    public void avoidsIntermediateOverflow() {
        assertEquals(Long.MAX_VALUE, InventoryEngine.calculateNewWeightedAverage(
                Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, 0));
    }

    @Test
    public void scaledApiRejectsUnrepresentableLegacyQuantityWithoutBreakingLegacyApi() {
        assertEquals(20L, InventoryEngine.calculateNewWeightedAverage(
                10_000_000_000_000L, 10L, 10_000_000_000_000L, 30L, 0L));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsNegativeStockOrCost() {
        InventoryEngine.calculateNewWeightedAverage(2, 10, -1, 20, 0);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsZeroPurchaseQuantity() {
        InventoryEngine.calculateNewWeightedAverage(2, 10, 0, 20, 0);
    }

    @Test
    public void weightedAverageUsesFractionalScaledQuantities() {
        assertEquals(150L, InventoryEngine.calculateNewWeightedAverageScaled(
                500_000L, 100L, 500_000L, 200L, 0L));
        assertEquals(150L, InventoryEngine.valueAtAverageCostScaled(1_000_000L, 150L));
        assertEquals(75L, InventoryEngine.valueAtAverageCostScaled(500_000L, 150L));
    }

    @Test(expected = ArithmeticException.class)
    public void rejectsScaledInventoryValueOverflow() {
        InventoryEngine.valueAtAverageCostScaled(Long.MAX_VALUE, Long.MAX_VALUE);
    }
    @Test(expected = IllegalArgumentException.class)
    public void scaledAverageRejectsNegativeCurrentStock() {
        InventoryEngine.calculateNewWeightedAverageScaled(-1L, 100L, 1_000_000L, 100L, 0L);
    }

    @Test(expected = IllegalArgumentException.class)
    public void scaledAverageRejectsZeroPurchaseQuantity() {
        InventoryEngine.calculateNewWeightedAverageScaled(1_000_000L, 100L, 0L, 100L, 0L);
    }

    @Test(expected = IllegalArgumentException.class)
    public void scaledAverageRejectsNegativePurchaseQuantity() {
        InventoryEngine.calculateNewWeightedAverageScaled(1_000_000L, 100L, -1L, 100L, 0L);
    }

    @Test
    public void scaledAverageAcceptsFractionalPurchaseAndExistingStock() {
        assertEquals(125L, InventoryEngine.calculateNewWeightedAverageScaled(
                500_000L, 100L, 500_000L, 150L, 0L));
    }
}
