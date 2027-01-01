package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

public class ExpiryAlertServiceTest {
    @Test
    public void upcomingExpiryIncludesTodayAndConfiguredWindowOnly() {
        InventoryItem today = item("today", "2027-01-01");
        InventoryItem within = item("within", "2027-01-08");
        InventoryItem beyond = item("beyond", "2027-01-09");
        InventoryItem expired = item("expired", "2026-12-31");
        InventoryItem invalid = item("invalid", "2027-02-30");
        List<InventoryItem> result = ExpiryAlertService.filterUpcoming(
                Arrays.asList(beyond, invalid, expired, within, today),
                ExpiryAlertService.epochDayUtc(1_798_761_600_000L), 7);
        assertEquals(2, result.size());
        assertEquals("today", result.get(0).itemId);
        assertEquals("within", result.get(1).itemId);
    }

    @Test
    public void expiryAlertsIgnoreInactiveAndMissingExpiryDates() {
        InventoryItem inactive = item("inactive", "2027-01-02");
        inactive.isActive = false;
        InventoryItem missing = item("missing", null);
        List<InventoryItem> result = ExpiryAlertService.filterUpcoming(
                Arrays.asList(inactive, missing),
                ExpiryAlertService.epochDayUtc(1_798_761_600_000L), 7);
        assertTrue(result.isEmpty());
    }

    private static InventoryItem item(String id, String expiryDate) {
        InventoryItem item = new InventoryItem();
        item.itemId = id;
        item.itemName = id;
        item.expiryDate = expiryDate;
        item.isActive = true;
        return item;
    }
}
