package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.math.BigDecimal;
import org.junit.Test;

public class QuantityMathTest {
    @Test public void financialDisplayMagnitudeHandlesLongMinimumExactly() {
        assertEquals("9223372036854775808",
                FinancialMath.absoluteForDisplay(Long.MIN_VALUE));
        assertEquals("0", FinancialMath.absoluteForDisplay(0L));
        assertEquals("42", FinancialMath.absoluteForDisplay(-42L));
    }

    @Test public void financialSubtractRejectsSignedOverflow() {
        try {
            FinancialMath.subtract(Long.MIN_VALUE, 1L);
            fail("financial subtraction overflow wrapped");
        } catch (ArithmeticException expected) {
            // Signed ledger arithmetic must remain exact.
        }
    }

    @Test public void fractionalQuantityUsesSixDecimalPlaces() {
        assertEquals(1250000L, QuantityMath.toScaled(new BigDecimal("1.25")));
        assertEquals(new BigDecimal("1.250000"), QuantityMath.fromScaled(1250000L));
    }

    @Test public void convertsFractionalPacksToBaseUnits() {
        assertEquals(2500000L, QuantityMath.convertToBase(500000L, 5000000L));
    }

    @Test public void moneyUsesFractionalQuantityAndHalfUpRounding() {
        assertEquals(375L, QuantityMath.moneyForQuantity(300L, 1250000L));
        assertEquals(2L, QuantityMath.moneyForQuantity(1L, 1500000L));
    }

    @Test public void legacyQuantityProjectionFloorsWithoutLosingCanonicalFraction() {
        assertEquals(1L, QuantityMath.wholeUnitsFloor(1999999L));
        assertEquals(0L, QuantityMath.wholeUnitsFloor(999999L));
    }

    @Test public void scaledStockArithmeticAllowsFractionsAndRejectsNegativeStock() {
        assertEquals(1750000L, QuantityMath.addStock(1250000L, 500000L));
        assertEquals(750000L, QuantityMath.subtractStock(1250000L, 500000L));
        try {
            QuantityMath.subtractStock(900000L, 1000000L);
            fail("negative stock accepted");
        } catch (IllegalStateException expected) {
            assertEquals("الكمية المطلوبة تتجاوز المخزون المتاح", expected.getMessage());
        }
    }

    @Test public void permitsExactStockConsumption() {
        assertEquals(0L, QuantityMath.subtractStock(1500000L, 1500000L));
    }

    @Test public void rejectsScaledQuantityOverflow() {
        try {
            QuantityMath.toScaled(new BigDecimal("9223372036854.775808"));
            fail("overflow accepted");
        } catch (ArithmeticException expected) {
            // Exact conversion must reject overflow.
        }
    }

    @Test public void rejectsUnitConversionOverflow() {
        try {
            QuantityMath.convertToBase(Long.MAX_VALUE, 2000000L);
            fail("overflow accepted");
        } catch (ArithmeticException expected) {
            // Exact conversion must reject overflow.
        }
    }

    @Test public void rejectsStockAdditionOverflow() {
        try {
            QuantityMath.addStock(Long.MAX_VALUE, 1L);
            fail("overflow accepted");
        } catch (ArithmeticException expected) {
            // Exact arithmetic must reject overflow.
        }
    }
    @Test(expected = IllegalArgumentException.class)
    public void rejectsNegativeEnteredQuantity() {
        QuantityMath.toScaled(new BigDecimal("-0.25"));
    }

    @Test(expected = IllegalStateException.class)
    public void rejectsNegativeAvailableStock() {
        QuantityMath.subtractStock(-1L, 1L);
    }

    @Test(expected = IllegalStateException.class)
    public void rejectsZeroRequestedStock() {
        QuantityMath.subtractStock(1_000_000L, 0L);
    }

    @Test(expected = IllegalStateException.class)
    public void rejectsNegativeRequestedStock() {
        QuantityMath.subtractStock(1_000_000L, -1L);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsNegativeUnitConversionFactor() {
        QuantityMath.convertToBase(1_000_000L, -1L);
    }
}
