package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public class EscrowSettlementServiceTest {
    @Test
    public void settlesOnlyWithinTheHeldAmountAndKeepsCurrency() {
        EscrowSettlementService.Settlement settlement =
                EscrowSettlementService.settle("YER", 10_000, 6_000, 2_500);
        assertEquals("YER", settlement.currencyCode);
        assertEquals(1_500L, settlement.remainingAmount);
        assertFalse(settlement.fullySettled());

        EscrowSettlementService.Settlement complete =
                EscrowSettlementService.settle("SAR", 5_000, 3_000, 2_000);
        assertEquals("SAR", complete.currencyCode);
        assertTrue(complete.fullySettled());
    }

    @Test
    public void rejectsOverSettlementAndNegativeAmounts() {
        expectIllegalState(() -> EscrowSettlementService.settle("YER", 100, 80, 21));
        expectIllegalArgument(() -> EscrowSettlementService.settle("YER", 100, -1, 0));
    }

    @Test
    public void doesNotAllowCurrencyMixingThroughUnsupportedCodes() {
        expectIllegalArgument(() -> EscrowSettlementService.settle("USD", 100, 0, 0));
    }

    private static void expectIllegalState(Runnable action) {
        try {
            action.run();
            fail("Expected over-settlement to be rejected");
        } catch (IllegalStateException expected) {
            // expected
        }
    }

    private static void expectIllegalArgument(Runnable action) {
        try {
            action.run();
            fail("Expected invalid settlement to be rejected");
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }
}
