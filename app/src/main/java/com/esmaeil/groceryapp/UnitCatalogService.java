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

    public static Unit addCustomUnit(AppDatabase database, String unitName) {
        AppUser actor = SessionManager.require(
                database, SessionManager.Permission.MANAGE_INVENTORY);
        String normalized = unitName == null ? "" : unitName.trim();
        if (normalized.isEmpty() || normalized.length() > 40) {
            throw new IllegalArgumentException("اسم الوحدة مطلوب وبحد أقصى 40 حرفاً");
        }
        final Unit[] result = new Unit[1];
        database.runInTransaction(() -> {
            Unit existing = database.inventoryDao().getUnitByName(normalized);
            if (existing != null) {
                result[0] = existing;
                return;
            }
            Unit unit = new Unit();
            unit.unitId = java.util.UUID.randomUUID().toString();
            unit.unitName = normalized;
            database.inventoryDao().insertUnitIfMissing(unit);
            AccountingAccounts.audit(database, actor.userId, "CREATE", "UNIT",
                    unit.unitId, "إضافة وحدة قياس " + normalized,
                    System.currentTimeMillis());
            result[0] = unit;
        });
        return result[0];
    }
}
