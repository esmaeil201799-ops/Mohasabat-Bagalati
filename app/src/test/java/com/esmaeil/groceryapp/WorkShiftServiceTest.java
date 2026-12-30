package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

public class WorkShiftServiceTest {
    @Test
    public void expectedCashUsesExactSignedMovementArithmetic() {
        assertEquals(1250L, WorkShiftService.expectedCash(1000L, 500L, 200L, 50L));
    }

    @Test
    public void expectedCashRejectsOverflow() {
        assertThrows(ArithmeticException.class, () -> WorkShiftService.expectedCash(
                Long.MAX_VALUE, 1L, 0L, 0L));
    }

    @Test
    public void differenceRejectsOverflow() {
        assertThrows(ArithmeticException.class, () -> WorkShiftService.difference(
                Long.MIN_VALUE, Long.MAX_VALUE));
    }

    @Test
    public void refundGuardRejectsInsufficientCash() {
        assertThrows(IllegalStateException.class,
                () -> WorkShiftService.assertCashRefundAvailable(99L, 100L));
    }
}
