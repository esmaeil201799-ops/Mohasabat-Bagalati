package com.esmaeil.groceryapp;

import java.util.UUID;

/** Controlled catalog maintenance; posted invoice snapshots are never rewritten. */
public final class InventoryCatalogService {
    private final AppDatabase database;

    public InventoryCatalogService(AppDatabase database) {
        this.database = database;
    }

    /** Archives an item without deleting its stock movements or accounting history. */
    public void archiveItem(String itemId, String reason) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_INVENTORY);
        if (itemId == null || itemId.trim().isEmpty()
                || reason == null || reason.trim().isEmpty()) {
            throw new IllegalArgumentException("الصنف وسبب الإيقاف مطلوبان");
        }
        database.runInTransaction(() -> {
            InventoryItem item = database.inventoryDao().getItem(itemId);
            if (item == null || !item.isActive) {
                throw new IllegalStateException("الصنف غير موجود أو موقوف مسبقاً");
            }
            if (item.quantityScaled != 0 || item.quantity != 0) {
                throw new IllegalStateException("لا يمكن إيقاف صنف له رصيد مخزني؛ سوِّ الرصيد أولاً");
            }
            if (database.inventoryDao().softDeleteItem(itemId) != 1) {
                throw new IllegalStateException("تعذر إيقاف الصنف");
            }
            AccountingAccounts.audit(database, actor.userId, "ARCHIVE", "INVENTORY_ITEM",
                    itemId, reason.trim(), System.currentTimeMillis());
        });
    }

    /** Restores an archived item; all historical records remain linked to the same item ID. */
    public void restoreItem(String itemId, String reason) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_INVENTORY);
        if (itemId == null || itemId.trim().isEmpty()
                || reason == null || reason.trim().isEmpty()) {
            throw new IllegalArgumentException("الصنف وسبب الاستعادة مطلوبان");
        }
        database.runInTransaction(() -> {
            InventoryItem item = database.inventoryDao().getItem(itemId);
            if (item == null || item.isActive) {
                throw new IllegalStateException("الصنف غير موجود في الأرشيف");
            }
            if (database.inventoryDao().restoreItem(itemId) != 1) {
                throw new IllegalStateException("تعذرت استعادة الصنف");
            }
            AccountingAccounts.audit(database, actor.userId, "RESTORE", "INVENTORY_ITEM",
                    itemId, reason.trim(), System.currentTimeMillis());
        });
    }

    public ItemBarcode addBarcode(String itemId, String barcodeValue) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_INVENTORY);
        String normalized = barcodeValue == null ? "" : barcodeValue.trim();
        if (itemId == null || itemId.trim().isEmpty() || normalized.isEmpty()) {
            throw new IllegalArgumentException("الصنف والباركود مطلوبان");
        }
        final ItemBarcode[] result = new ItemBarcode[1];
        database.runInTransaction(() -> {
            InventoryItem item = database.inventoryDao().getItem(itemId);
            if (item == null || !item.isActive) {
                throw new IllegalArgumentException("الصنف غير موجود أو موقوف");
            }
            ItemBarcode barcode = new ItemBarcode();
            barcode.barcodeId = UUID.randomUUID().toString();
            barcode.itemId = itemId;
            barcode.barcode = normalized;
            barcode.createdAt = System.currentTimeMillis();
            database.inventoryDao().insertBarcode(barcode);
            AccountingAccounts.audit(database, actor.userId, "CREATE", "ITEM_BARCODE",
                    barcode.barcodeId, "إضافة باركود للصنف " + item.itemName,
                    barcode.createdAt);
            result[0] = barcode;
        });
        return result[0];
    }

    public void setBarcodeActive(String barcodeId, boolean active, String reason) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_INVENTORY);
        if (barcodeId == null || barcodeId.trim().isEmpty()
                || reason == null || reason.trim().isEmpty()) {
            throw new IllegalArgumentException("الباركود وسبب التغيير مطلوبان");
        }
        database.runInTransaction(() -> {
            int changed = active
                    ? database.inventoryDao().enableBarcode(barcodeId)
                    : database.inventoryDao().disableBarcode(barcodeId);
            if (changed != 1) {
                throw new IllegalStateException("الباركود غير موجود أو حالته لا تسمح بالتغيير");
            }
            AccountingAccounts.audit(database, actor.userId,
                    active ? "ENABLE" : "DISABLE", "ITEM_BARCODE", barcodeId,
                    reason.trim(), System.currentTimeMillis());
        });
    }


    public void createUnitConversion(String itemId, String unitId, long factorScaled,
                                     String reason) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_INVENTORY);
        if (itemId == null || unitId == null || factorScaled <= 0
                || reason == null || reason.trim().isEmpty()) {
            throw new IllegalArgumentException("الصنف والوحدة ومعامل التحويل والسبب مطلوبة");
        }
        database.runInTransaction(() -> {
            InventoryItem item = database.inventoryDao().getItem(itemId);
            if (item == null || !item.isActive || unitId.equals(item.baseUnitId)
                    || database.inventoryDao().getUnitName(unitId) == null
                    || database.inventoryDao().getUnitConversionForManagement(itemId, unitId) != null) {
                throw new IllegalArgumentException("الصنف أو الوحدة غير صالحين أو التحويل موجود مسبقاً");
            }
            UnitConversion conversion = new UnitConversion();
            conversion.conversionId = UUID.randomUUID().toString();
            conversion.itemId = itemId;
            conversion.unitId = unitId;
            conversion.baseUnitsPerUnitScaled = factorScaled;
            conversion.baseUnitsPerUnit = factorScaled / QuantityMath.SCALE;
            conversion.isActive = true;
            database.erpDao().insertUnitConversion(conversion);
            AccountingAccounts.audit(database, actor.userId, "CREATE", "UNIT_CONVERSION",
                    conversion.conversionId, reason.trim(), System.currentTimeMillis());
        });
    }

    /** Returns immutable conversion-change snapshots stored in Room app_settings. */
    public java.util.List<AppSetting> getUnitConversionHistory(String conversionId) {
        SessionManager.require(database, SessionManager.Permission.MANAGE_INVENTORY);
        if (conversionId == null || conversionId.trim().isEmpty()) {
            throw new IllegalArgumentException("معرّف تحويل الوحدة مطلوب");
        }
        return database.erpDao().getSettingsByPrefix(
                "unit_conversion_history:" + conversionId + ":");
    }

    public void updateUnitConversion(String itemId, String unitId, long factorScaled,
                                     boolean active, String reason) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_INVENTORY);
        if (itemId == null || unitId == null || factorScaled <= 0
                || reason == null || reason.trim().isEmpty()) {
            throw new IllegalArgumentException("الصنف والوحدة ومعامل التحويل والسبب مطلوبة");
        }
        database.runInTransaction(() -> {
            InventoryItem item = database.inventoryDao().getItem(itemId);
            UnitConversion conversion = database.inventoryDao().getUnitConversionForManagement(itemId, unitId);
            if (item == null || conversion == null) {
                throw new IllegalArgumentException("تعريف الصنف أو الوحدة غير موجود");
            }
            long previousFactorScaled = conversion.baseUnitsPerUnitScaled > 0
                    ? conversion.baseUnitsPerUnitScaled
                    : Math.multiplyExact(conversion.baseUnitsPerUnit, QuantityMath.SCALE);
            boolean previousActive = conversion.isActive;
            long changedAt = System.currentTimeMillis();
            String historyKey = "unit_conversion_history:" + conversion.conversionId
                    + ":" + changedAt + ":" + UUID.randomUUID();
            String historyValue = previousFactorScaled + "|" + factorScaled + "|"
                    + previousActive + "|" + active + "|" + reason.trim();
            // The immutable history row and conversion update share one Room transaction.
            // If the conversion update or audit fails, Room rolls both changes back.
            database.erpDao().putSetting(historyKey, historyValue);
            conversion.baseUnitsPerUnitScaled = factorScaled;
            conversion.baseUnitsPerUnit = factorScaled / QuantityMath.SCALE;
            conversion.isActive = active;
            if (database.inventoryDao().updateUnitConversion(conversion) != 1) {
                throw new IllegalStateException("تعذر تحديث تحويل الوحدة؛ أُلغي سجل التغيير أيضاً");
            }
            AccountingAccounts.audit(database, actor.userId, "UPDATE", "UNIT_CONVERSION",
                    conversion.conversionId, "معامل التحويل: " + previousFactorScaled
                            + " → " + factorScaled + "؛ نشط: " + previousActive
                            + " → " + active + "؛ السبب: " + reason.trim(), changedAt);
        });
    }
}
