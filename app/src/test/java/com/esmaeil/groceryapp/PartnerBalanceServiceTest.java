package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

public class PartnerBalanceServiceTest {
    @Test
    public void customerAndSupplierMovementsUseOppositeNaturalDirections() {
        assertEquals(125L, PartnerBalanceService.balanceMovement(
                BusinessPartner.TYPE_CUSTOMER, 200L, 75L));
        assertEquals(-125L, PartnerBalanceService.balanceMovement(
                BusinessPartner.TYPE_CUSTOMER, 75L, 200L));
        assertEquals(125L, PartnerBalanceService.balanceMovement(
                BusinessPartner.TYPE_SUPPLIER, 75L, 200L));
        assertEquals(-125L, PartnerBalanceService.balanceMovement(
                BusinessPartner.TYPE_SUPPLIER, 200L, 75L));
    }

    @Test
    public void labelsDistinguishAmountsOwedByAndOwedToEachPartnerType() {
        assertEquals("عليه (مدين)", PartnerBalanceService.balanceLabel(
                BusinessPartner.TYPE_CUSTOMER, 10L));
        assertEquals("له (دائن)", PartnerBalanceService.balanceLabel(
                BusinessPartner.TYPE_CUSTOMER, -10L));
        assertEquals("له (دائن)", PartnerBalanceService.balanceLabel(
                BusinessPartner.TYPE_SUPPLIER, 10L));
        assertEquals("عليه (مدين)", PartnerBalanceService.balanceLabel(
                BusinessPartner.TYPE_SUPPLIER, -10L));
        assertEquals("متزن", PartnerBalanceService.balanceLabel(
                BusinessPartner.TYPE_CUSTOMER, 0L));
    }

    @Test
    public void partnerMovementRejectsInvalidLinesAndOverflow() {
        expectIllegalArgument(() -> PartnerBalanceService.balanceMovement(
                BusinessPartner.TYPE_CUSTOMER, -1L, 0L));
        expectIllegalArgument(() -> PartnerBalanceService.balanceMovement(
                BusinessPartner.TYPE_CUSTOMER, 1L, 1L));
    }

    private static void expectIllegalArgument(Runnable action) {
        try {
            action.run();
            fail("invalid partner movement accepted");
        } catch (IllegalArgumentException expected) {
            // Expected validation failure.
        }
    }

}
