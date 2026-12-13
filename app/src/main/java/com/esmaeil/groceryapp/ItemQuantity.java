package com.esmaeil.groceryapp;

/** Resolves an immutable conversion factor for one invoice line. */
public final class ItemQuantity {
    private ItemQuantity() {}

    public static long factorFor(AppDatabase database, InventoryItem item, String selectedUnitId) {
        if (selectedUnitId == null || selectedUnitId.trim().isEmpty()
                || selectedUnitId.equals(item.baseUnitId)) {
            return QuantityMath.SCALE;
        }
        UnitConversion conversion = database.inventoryDao()
                .getUnitConversion(item.itemId, selectedUnitId);
        if (conversion == null || !conversion.isActive
                || conversion.baseUnitsPerUnitScaled <= 0) {
            throw new IllegalArgumentException("وحدة الصنف غير مفعلة أو معامل تحويلها غير صالح");
        }
        return conversion.baseUnitsPerUnitScaled;
    }
}
