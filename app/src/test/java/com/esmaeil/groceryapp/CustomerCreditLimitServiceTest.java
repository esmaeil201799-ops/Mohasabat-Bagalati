package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

public class CustomerCreditLimitServiceTest {
    @Test public void acceptsExposureAtOrBelowLimit() {
        assertEquals(100L, CustomerCreditLimitService.proposedExposure(60, 40, 100));
        assertEquals(99L, CustomerCreditLimitService.proposedExposure(60, 39, 100));
    }

    @Test public void rejectsExposureAboveLimit() {
        try {
            CustomerCreditLimitService.proposedExposure(60, 41, 100);
            fail("credit above configured limit accepted");
        } catch (IllegalStateException expected) { }
    }

    @Test public void rejectsNegativeValues() {
        try {
            CustomerCreditLimitService.proposedExposure(-1, 1, 10);
            fail("negative exposure accepted");
        } catch (IllegalArgumentException expected) { }
    }

    @Test public void settingsAreSeparatedByCustomerAndCurrency() {
        assertEquals("customer_credit_limit:p1:YER",
                CustomerCreditLimitService.key("p1", MoneyCurrency.YER));
        assertEquals("customer_credit_limit:p1:SAR",
                CustomerCreditLimitService.key("p1", MoneyCurrency.SAR));
    }
}
