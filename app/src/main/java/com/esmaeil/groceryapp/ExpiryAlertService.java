package com.esmaeil.groceryapp;

import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** Stores the advance-expiry alert window and selects active items by expiryDate (UTC day). */
public final class ExpiryAlertService {
    public static final String ALERT_DAYS_SETTING_KEY = "inventory_expiry_alert_days";
    public static final int DEFAULT_ALERT_DAYS = 7;
    public static final int MAX_ALERT_DAYS = 3650;
    private static final long MILLIS_PER_DAY = 86_400_000L;

    private final AppDatabase database;

    public ExpiryAlertService(AppDatabase database) {
        if (database == null) {
            throw new IllegalArgumentException("قاعدة البيانات مطلوبة");
        }
        this.database = database;
    }

    public void setAlertDays(int days) {
        validateAlertDays(days);
        database.erpDao().putSetting(ALERT_DAYS_SETTING_KEY, Integer.toString(days));
    }

    public int getAlertDays() {
        String stored = database.erpDao().getSetting(ALERT_DAYS_SETTING_KEY);
        if (stored == null) {
            return DEFAULT_ALERT_DAYS;
        }
        try {
            int days = Integer.parseInt(stored);
            validateAlertDays(days);
            return days;
        } catch (IllegalArgumentException invalidSetting) {
            return DEFAULT_ALERT_DAYS;
        }
    }

    public List<InventoryItem> getUpcomingExpiryItems(long todayEpochDay) {
        return filterUpcoming(database.inventoryDao().getAllItems(), todayEpochDay,
                getAlertDays());
    }

    public static List<InventoryItem> filterUpcoming(List<InventoryItem> items,
                                                       long todayEpochDay, int alertDays) {
        validateAlertDays(alertDays);
        if (items == null || items.isEmpty()) {
            return Collections.emptyList();
        }
        long lastAlertDay = Math.addExact(todayEpochDay, alertDays);
        List<InventoryItem> result = new ArrayList<>();
        for (InventoryItem item : items) {
            if (item == null || !item.isActive || item.expiryDate == null
                    || item.expiryDate.trim().isEmpty()) {
                continue;
            }
            long expiryDay = parseExpiryEpochDay(item.expiryDate);
            if (expiryDay >= todayEpochDay && expiryDay <= lastAlertDay) {
                result.add(item);
            }
        }
        // Avoid Comparator factory methods added in API 24; minSdk is 23.
        Collections.sort(result, new Comparator<InventoryItem>() {
            @Override
            public int compare(InventoryItem left, InventoryItem right) {
                int byExpiry = Long.compare(parseExpiryEpochDay(left.expiryDate),
                        parseExpiryEpochDay(right.expiryDate));
                if (byExpiry != 0) {
                    return byExpiry;
                }
                String leftName = left.itemName == null ? "" : left.itemName;
                String rightName = right.itemName == null ? "" : right.itemName;
                return String.CASE_INSENSITIVE_ORDER.compare(leftName, rightName);
            }
        });
        return Collections.unmodifiableList(result);
    }

    /** Converts a timestamp to a UTC calendar day for deterministic expiry comparisons. */
    public static long epochDayUtc(long epochMillis) {
        return Math.floorDiv(epochMillis, MILLIS_PER_DAY);
    }

    private static void validateAlertDays(int days) {
        if (days < 0 || days > MAX_ALERT_DAYS) {
            throw new IllegalArgumentException("مدة التنبيه يجب أن تكون بين 0 و3650 يوماً");
        }
    }

    private static long parseExpiryEpochDay(String value) {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
        format.setLenient(false);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        ParsePosition position = new ParsePosition(0);
        Date parsed = format.parse(value, position);
        if (parsed == null || position.getIndex() != value.length()) {
            return Long.MIN_VALUE;
        }
        // Round-trip rejects dates normalized by the parser or non-canonical formats.
        if (!format.format(parsed).equals(value)) {
            return Long.MIN_VALUE;
        }
        return epochDayUtc(parsed.getTime());
    }
}
