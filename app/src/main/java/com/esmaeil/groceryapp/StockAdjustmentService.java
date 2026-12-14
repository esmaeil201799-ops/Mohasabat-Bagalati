package com.esmaeil.groceryapp;

import java.util.UUID;

/** Reconciles a physical stock count through a balanced, auditable journal transaction. */
public final class StockAdjustmentService {
    private final AppDatabase database;

    public StockAdjustmentService(AppDatabase database) {
        this.database = database;
    }

    public void adjustToPhysicalCount(String itemId, long physicalQuantityScaled,
                                      long unitCost, String reason, String idempotencyKey) {
        AppUser actor = SessionManager.require(database,
                SessionManager.Permission.MANAGE_INVENTORY);
        if (itemId == null || itemId.trim().isEmpty() || physicalQuantityScaled < 0
                || unitCost < 0 || reason == null || reason.trim().isEmpty()
                || idempotencyKey == null || idempotencyKey.trim().isEmpty()) {
            throw new IllegalArgumentException("الصنف والكمية الفعلية والسبب ومفتاح العملية مطلوبة");
        }
        database.runInTransaction(() -> {
            StockMovement previous = database.inventoryDao().getMovementByReference(
                    idempotencyKey, "STOCK_ADJUSTMENT");
            if (previous != null) {
                if (!itemId.equals(previous.itemId)
                        || previous.quantityChangeScaled != physicalQuantityScaled) {
                    throw new IllegalStateException("مفتاح التسوية مستخدم لعملية مختلفة");
                }
                return;
            }
            InventoryItem item = database.inventoryDao().getItem(itemId);
            if (item == null || !item.isActive) {
                throw new IllegalArgumentException("الصنف غير موجود أو غير نشط");
            }
            String currency = MoneyCurrency.requireSupported(item.currencyCode);
            long difference = Math.subtractExact(physicalQuantityScaled, item.quantityScaled);
            if (difference == 0) {
                throw new IllegalStateException("الكمية الفعلية تطابق رصيد النظام؛ لا توجد تسوية");
            }
            long valuationCost = item.purchasePriceAverage > 0
                    ? item.purchasePriceAverage : unitCost;
            if (difference > 0 && valuationCost <= 0) {
                throw new IllegalArgumentException("أدخل تكلفة الوحدة عند زيادة صنف بلا متوسط تكلفة");
            }
            long absoluteDifference = Math.abs(difference);
            long adjustmentValue = InventoryEngine.valueAtAverageCostScaled(
                    absoluteDifference, valuationCost);
            if (adjustmentValue <= 0) {
                throw new IllegalArgumentException("قيمة التسوية يجب أن تكون موجبة");
            }
            String inventory = AccountingAccounts.account(database, "system-inventory",
                    "المخزون", "ASSET", currency);
            String offset = difference > 0
                    ? AccountingAccounts.account(database, "system-stock-gain",
                    "فائض تسوية المخزون", "INCOME", currency)
                    : AccountingAccounts.account(database, "system-stock-loss",
                    "عجز تسوية المخزون", "EXPENSE", currency);
            long nextAverage = difference > 0
                    ? InventoryEngine.calculateNewWeightedAverageScaled(
                    item.quantityScaled, item.purchasePriceAverage, difference, valuationCost, 0)
                    : (physicalQuantityScaled == 0 ? 0 : item.purchasePriceAverage);
            JournalEntry entry = AccountingAccounts.newEntry(database,
                    "تسوية جرد للصنف " + item.itemName + " — " + reason.trim(),
                    "STOCK_ADJUSTMENT", idempotencyKey, adjustmentValue);
            JournalLine debit = difference > 0
                    ? AccountingAccounts.line(entry.entryId, inventory, null, adjustmentValue, 0)
                    : AccountingAccounts.line(entry.entryId, offset, null, adjustmentValue, 0);
            JournalLine credit = difference > 0
                    ? AccountingAccounts.line(entry.entryId, offset, null, 0, adjustmentValue)
                    : AccountingAccounts.line(entry.entryId, inventory, null, 0, adjustmentValue);
            AccountingEngine.postLines(database, entry, java.util.Arrays.asList(debit, credit));
            if (database.inventoryDao().updateStockScaled(itemId,
                    QuantityMath.wholeUnitsFloor(physicalQuantityScaled),
                    physicalQuantityScaled, nextAverage) != 1) {
                throw new IllegalStateException("تعذر تحديث رصيد المخزون؛ أُلغيت التسوية");
            }
            StockMovement movement = new StockMovement();
            movement.movementId = UUID.randomUUID().toString();
            movement.itemId = itemId;
            movement.referenceId = idempotencyKey;
            movement.movementType = "STOCK_ADJUSTMENT";
            movement.quantityChange = difference / QuantityMath.SCALE;
            movement.quantityChangeScaled = difference;
            movement.costAtTheTime = valuationCost;
            movement.currencyCode = currency;
            movement.date = entry.date;
            database.inventoryDao().insertMovement(movement);
            AccountingAccounts.audit(database, actor.userId, "ADJUST",
                    "STOCK_MOVEMENT", movement.movementId,
                    "تسوية جرد من " + QuantityMath.fromScaled(item.quantityScaled)
                            + " إلى " + QuantityMath.fromScaled(physicalQuantityScaled)
                            + " " + currency + "؛ السبب: " + reason.trim(),
                    System.currentTimeMillis());
        });
    }
}
