package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public class StockMovementSummaryTest {
    @Test
    public void separatesIncomingOutgoingAndUsesCurrentStoredBalance() {
        StockMovement purchase = movement(5_500_000L, 0L);
        StockMovement adjustment = movement(1_000_000L, 0L);
        StockMovement sale = movement(-2_000_000L, 0L);

        StockMovementSummary summary = StockMovementSummary.from(
                Arrays.asList(purchase, adjustment, sale), 4_500_000L);

        assertEquals(6_500_000L, summary.incomingScaled);
        assertEquals(2_000_000L, summary.outgoingScaled);
        assertEquals(4_500_000L, summary.currentBalanceScaled);
        assertEquals(3, summary.movementCount);
    }

    @Test
    public void legacyWholeUnitMovementFallsBackWhenScaledValueIsZero() {
        StockMovement legacy = movement(0L, -3L);
        StockMovementSummary summary = StockMovementSummary.from(
                Collections.singletonList(legacy), 0L);
        assertEquals(0L, summary.incomingScaled);
        assertEquals(3L * QuantityMath.SCALE, summary.outgoingScaled);
    }

    private static StockMovement movement(long scaled, long legacyWholeUnits) {
        StockMovement movement = new StockMovement();
        movement.quantityChangeScaled = scaled;
        movement.quantityChange = legacyWholeUnits;
        return movement;
    }
}
