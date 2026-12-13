package com.esmaeil.groceryapp;

/** Ensures common grocery units exist without replacing user-defined units. */
public final class UnitCatalogService {
    private static final String[][] STANDARD_UNITS = {
            {"piece", "حبة"},
            {"carton", "كرتون"},
            {"kilogram", "كيلو"},
            {"gram", "جرام"},
            {"liter", "لتر"},
            {"pack", "عبوة"},
            {"bag", "كيس"},
            {"box", "علبة"}
    };

    private UnitCatalogService() {}

    public static void ensureStandardUnits(AppDatabase database) {
        if (database == null) {
            throw new IllegalArgumentException("قاعدة البيانات مطلوبة");
        }
        database.runInTransaction(() -> {
            for (String[] definition : STANDARD_UNITS) {
                Unit unit = new Unit();
                unit.unitId = definition[0];
                unit.unitName = definition[1];
                database.inventoryDao().insertUnitIfMissing(unit);
            }
        });
    }
}
