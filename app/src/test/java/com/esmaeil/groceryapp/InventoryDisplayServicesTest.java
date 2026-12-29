package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class InventoryDisplayServicesTest {
    @Test
    public void quantitySummaryShowsStockInBaseAndEveryActiveConvertedUnit() {
        InventoryItem item = item("flour", "2026-12-31");
        item.quantityScaled = 2_500_000_000L; // 2,500 grams
        UnitConversion kilo = conversion("flour", "kg", 1_000_000_000L, true);
        UnitConversion bag = conversion("flour", "bag", 25_000_000_000L, true);
        UnitConversion disabled = conversion("flour", "case", 10_000_000_000L, false);
        UnitConversion otherItem = conversion("rice", "sack", 50_000_000_000L, true);
        Map<String, String> names = new HashMap<>();
        names.put("kg", "كيلو");
        names.put("bag", "كيس");
        names.put("case", "كرتون");
        names.put("sack", "شوال");

        List<InventoryQuantitySummaryService.UnitTotal> totals =
                InventoryQuantitySummaryService.summarize(item, "جرام",
                        Arrays.asList(kilo, bag, disabled, otherItem), names);

        assertEquals(3, totals.size());
        assertEquals("جرام", totals.get(0).unitName);
        assertEquals(new BigDecimal("2500.000000"), totals.get(0).quantity);
        assertEquals("كيلو", totals.get(1).unitName);
        assertEquals(new BigDecimal("2.500000"), totals.get(1).quantity);
        assertEquals("كيس", totals.get(2).unitName);
        assertEquals(new BigDecimal("0.100000"), totals.get(2).quantity);
    }

    @Test
    public void quantitySummaryReturnsZeroForEmptyStockAndImmutableResult() {
        InventoryItem item = item("sugar", null);
        List<InventoryQuantitySummaryService.UnitTotal> totals =
                InventoryQuantitySummaryService.summarize(item, "جرام",
                        Collections.emptyList(), Collections.emptyMap());
        assertEquals(BigDecimal.ZERO.setScale(6), totals.get(0).quantity);
        try {
            totals.clear();
            fail("summary should be immutable");
        } catch (UnsupportedOperationException expected) {
            assertTrue(true);
        }
    }

    @Test
    public void expiryFilterIncludesTodayAndConfiguredBoundaryAndSortsByDate() {
        long today = LocalDate.parse("2026-12-29").toEpochDay();
        InventoryItem inSevenDays = item("b", "2027-01-05");
        InventoryItem todayItem = item("a", "2026-12-29");
        InventoryItem expired = item("expired", "2026-12-28");
        InventoryItem beyondWindow = item("later", "2027-01-06");
        InventoryItem invalidDate = item("invalid", "2027-02-30");
        InventoryItem inactive = item("inactive", "2026-12-30");
        inactive.isActive = false;

        List<InventoryItem> upcoming = ExpiryAlertService.filterUpcoming(
                Arrays.asList(inSevenDays, expired, beyondWindow, invalidDate,
                        inactive, todayItem), today, 7);

        assertEquals(2, upcoming.size());
        assertEquals("a", upcoming.get(0).itemId);
        assertEquals("b", upcoming.get(1).itemId);
    }

    @Test
    public void expiryAlertWindowCanBeZeroAndRejectsOutOfRangeDays() {
        long today = LocalDate.parse("2026-12-29").toEpochDay();
        List<InventoryItem> todayOnly = ExpiryAlertService.filterUpcoming(
                Arrays.asList(item("today", "2026-12-29"),
                        item("tomorrow", "2026-12-30")), today, 0);
        assertEquals(1, todayOnly.size());
        try {
            ExpiryAlertService.filterUpcoming(Collections.emptyList(), today,
                    ExpiryAlertService.MAX_ALERT_DAYS + 1);
            fail("unsupported alert window accepted");
        } catch (IllegalArgumentException expected) {
            assertTrue(true);
        }
    }

    private static InventoryItem item(String id, String expiryDate) {
        InventoryItem item = new InventoryItem();
        item.itemId = id;
        item.itemName = id;
        item.baseUnitId = "g";
        item.quantityScaled = 0;
        item.expiryDate = expiryDate;
        item.isActive = true;
        return item;
    }

    private static UnitConversion conversion(String itemId, String unitId,
                                             long factorScaled, boolean active) {
        UnitConversion conversion = new UnitConversion();
        conversion.itemId = itemId;
        conversion.unitId = unitId;
        conversion.baseUnitsPerUnitScaled = factorScaled;
        conversion.isActive = active;
        return conversion;
    }
}
