package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public class WorkShiftServiceTest {
    @Test
    public void expectedCashAddsReceiptsAndSubtractsPaymentsAndRefunds() {
        assertEquals(1_250L, WorkShiftService.expectedCash(1_000L, 500L, 200L, 50L));
    }

    @Test
    public void differenceClassifiesShortageSurplusAndMatch() {
        WorkShiftService.Difference shortage = WorkShiftService.difference(1_000L, 900L);
        assertEquals(-100L, shortage.amount);
        assertEquals(WorkShiftService.DifferenceType.SHORTAGE, shortage.type);

        WorkShiftService.Difference surplus = WorkShiftService.difference(1_000L, 1_075L);
        assertEquals(75L, surplus.amount);
        assertEquals(WorkShiftService.DifferenceType.SURPLUS, surplus.type);

        WorkShiftService.Difference matched = WorkShiftService.difference(1_000L, 1_000L);
        assertEquals(0L, matched.amount);
        assertEquals(WorkShiftService.DifferenceType.MATCHED, matched.type);
    }

    @Test
    public void closingAnAlreadyClosedShiftIsRejected() {
        WorkShiftService.assertCanClose("OPEN");
        try {
            WorkShiftService.assertCanClose("CLOSED");
            fail("Expected duplicate close to be rejected");
        } catch (IllegalStateException expected) {
            // expected
        }
    }

    @Test
    public void cashRefundCannotExceedAvailableCash() {
        WorkShiftService.assertCashRefundAvailable(500L, 500L);
        try {
            WorkShiftService.assertCashRefundAvailable(499L, 500L);
            fail("Expected insufficient cash to reject the refund");
        } catch (IllegalStateException expected) {
            // expected
        }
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
    public void cashierRoleCanManageItsOwnWorkShift() {
        assertTrue(SessionManager.isAllowed(
                AppUser.ROLE_CASHIER, SessionManager.Permission.MANAGE_WORK_SHIFT));
    }
}


