package com.esmaeil.groceryapp;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Update;
import java.util.List;

@Dao
public interface InventoryDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insertItem(InventoryItem item);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    void insertUnitIfMissing(Unit unit);

    @Query("SELECT * FROM units ORDER BY unitName COLLATE NOCASE")
    List<Unit> getAllUnits();

    @Query("SELECT * FROM units WHERE unitName = :unitName COLLATE NOCASE LIMIT 1")
    Unit getUnitByName(String unitName);

    @Query("SELECT * FROM inventory_items WHERE itemId = :itemId LIMIT 1")
    InventoryItem getItem(String itemId);

    @Query("SELECT i.* FROM inventory_items AS i LEFT JOIN item_barcodes AS b "
            + "ON b.itemId = i.itemId AND b.barcode = :barcode AND b.isActive = 1 "
            + "WHERE i.isActive = 1 AND (b.barcodeId IS NOT NULL OR "
            + "(i.barcode = :barcode AND NOT EXISTS (SELECT 1 FROM item_barcodes AS h "
            + "WHERE h.itemId = i.itemId AND h.barcode = :barcode))) LIMIT 1")
    InventoryItem getItemByBarcode(String barcode);

    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insertBarcode(ItemBarcode barcode);

    @Query("SELECT unitName FROM units WHERE unitId = :unitId LIMIT 1")
    String getUnitName(String unitId);

    @Query("SELECT * FROM unit_conversions WHERE itemId = :itemId AND unitId = :unitId LIMIT 1")
    UnitConversion getUnitConversionForManagement(String itemId, String unitId);

    @Query("SELECT * FROM unit_conversions WHERE itemId = :itemId AND unitId = :unitId AND isActive = 1 AND baseUnitsPerUnitScaled > 0 LIMIT 1")
    UnitConversion getUnitConversion(String itemId, String unitId);

    @Query("SELECT * FROM unit_conversions WHERE itemId = :itemId AND isActive = 1 ORDER BY conversionId")
    List<UnitConversion> getActiveUnitConversions(String itemId);

    @Update
    int updateUnitConversion(UnitConversion conversion);

    @Query("SELECT * FROM inventory_items WHERE isActive = 0 ORDER BY itemName COLLATE NOCASE")
    List<InventoryItem> getArchivedItems();

    @Query("UPDATE inventory_items SET isActive = 1 WHERE itemId = :itemId AND isActive = 0")
    int restoreItem(String itemId);

    @Query("SELECT * FROM item_barcodes WHERE itemId = :itemId ORDER BY createdAt, barcode")
    List<ItemBarcode> getBarcodesForItem(String itemId);

    @Query("UPDATE item_barcodes SET isActive = 0 WHERE barcodeId = :barcodeId AND isActive = 1")
    int disableBarcode(String barcodeId);

    @Query("UPDATE item_barcodes SET isActive = 1 WHERE barcodeId = :barcodeId AND isActive = 0")
    int enableBarcode(String barcodeId);

    @Query("SELECT * FROM stock_movements WHERE movementId = :movementId LIMIT 1")
    StockMovement getMovementById(String movementId);

    @Query("SELECT * FROM stock_movements WHERE referenceId = :referenceId "
            + "AND movementType = :movementType LIMIT 1")
    StockMovement getMovementByReference(String referenceId, String movementType);

    @Insert
    void insertMovement(StockMovement movement);

    @Query("SELECT * FROM stock_movements WHERE referenceId = :referenceId ORDER BY rowid DESC")
    List<StockMovement> getMovementsByReference(String referenceId);

    @Query("SELECT * FROM stock_movements WHERE itemId = :itemId "
            + "ORDER BY date DESC, movementId DESC")
    List<StockMovement> getMovementsForItem(String itemId);

    /** Reject reversal if any other stock movement was recorded after this return. */
    @Query("SELECT COUNT(*) FROM stock_movements WHERE itemId = :itemId AND rowid > "
            + "(SELECT COALESCE(MAX(rowid), 0) FROM stock_movements "
            + "WHERE itemId = :itemId AND referenceId = :referenceId)")
    int countLaterMovementsAfterReference(String itemId, String referenceId);

    @Query("SELECT * FROM inventory_items WHERE isActive = 1 ORDER BY itemName COLLATE NOCASE")
    List<InventoryItem> getAllItems();

    @Query("SELECT DISTINCT i.* FROM inventory_items AS i LEFT JOIN item_barcodes AS b "
            + "ON b.itemId = i.itemId AND b.isActive = 1 "
            + "WHERE i.isActive = 1 AND (i.itemName LIKE '%' || :query || '%' "
            + "OR i.barcode LIKE '%' || :query || '%' "
            + "OR b.barcode LIKE '%' || :query || '%') ORDER BY i.itemName COLLATE NOCASE")
    List<InventoryItem> searchItems(String query);

    @Update
    int updateItem(InventoryItem item);

    @Query("UPDATE inventory_items SET isActive = 0 WHERE itemId = :itemId AND isActive = 1")
    int softDeleteItem(String itemId);

    @Query("UPDATE inventory_items SET quantity = :quantity, quantityScaled = :quantityScaled, "
            + "purchasePriceAverage = :averageCost WHERE itemId = :itemId AND isActive = 1")
    int updateStockAndAverageCost(String itemId, long quantity, long quantityScaled,
                                  long averageCost);

    @Query("UPDATE inventory_items SET quantity = quantity - :quantity, "
            + "quantityScaled = quantityScaled - :quantityScaled "
            + "WHERE itemId = :itemId AND isActive = 1 "
            + "AND quantity >= :quantity AND quantityScaled >= :quantityScaled")
    int decreaseStock(String itemId, long quantity, long quantityScaled);

    /** Atomic canonical-stock update. quantity is only the legacy whole-unit projection. */
    @Query("UPDATE inventory_items SET quantity = :wholeQuantity, quantityScaled = :quantityScaled, "
            + "purchasePriceAverage = :averageCost WHERE itemId = :itemId AND isActive = 1")
    int updateStockScaled(String itemId, long wholeQuantity, long quantityScaled,
                          long averageCost);

    /** Atomic fractional stock decrease; sufficiency is checked only against canonical scaled stock. */
    @Query("UPDATE inventory_items SET quantity = :wholeQuantity, quantityScaled = :remainingScaled "
            + "WHERE itemId = :itemId AND isActive = 1 AND quantityScaled >= :requestedScaled")
    int decreaseStockScaled(String itemId, long wholeQuantity, long remainingScaled,
                            long requestedScaled);

    @Query("SELECT * FROM inventory_items WHERE isActive = 1 AND minStockAlert > 0 "
            + "AND quantityScaled <= CASE WHEN minStockAlert > 9223372036854 "
            + "THEN 9223372036854775807 ELSE minStockAlert * 1000000 END "
            + "ORDER BY quantityScaled, itemName COLLATE NOCASE")
    List<InventoryItem> getLowStockItems();

    /** Lifetime totals include legacy rows whose scaled quantity predates fractional stock. */
    @Query("SELECT "
            + "COALESCE(SUM(CASE WHEN movementType = 'OPENING_STOCK' AND (CASE WHEN quantityChangeScaled != 0 THEN quantityChangeScaled ELSE quantityChange * 1000000 END) > 0 THEN (CASE WHEN quantityChangeScaled != 0 THEN quantityChangeScaled ELSE quantityChange * 1000000 END) ELSE 0 END), 0) AS openingQuantityScaled, "
            + "COALESCE(SUM(CASE WHEN movementType = 'PURCHASE' AND (CASE WHEN quantityChangeScaled != 0 THEN quantityChangeScaled ELSE quantityChange * 1000000 END) > 0 THEN (CASE WHEN quantityChangeScaled != 0 THEN quantityChangeScaled ELSE quantityChange * 1000000 END) ELSE 0 END), 0) AS purchasedQuantityScaled, "
            + "COALESCE(SUM(CASE WHEN movementType = 'SALE' AND (CASE WHEN quantityChangeScaled != 0 THEN quantityChangeScaled ELSE quantityChange * 1000000 END) < 0 THEN -(CASE WHEN quantityChangeScaled != 0 THEN quantityChangeScaled ELSE quantityChange * 1000000 END) ELSE 0 END), 0) AS soldQuantityScaled, "
            + "COALESCE(SUM(CASE WHEN movementType = 'SALE_RETURN' AND (CASE WHEN quantityChangeScaled != 0 THEN quantityChangeScaled ELSE quantityChange * 1000000 END) > 0 THEN (CASE WHEN quantityChangeScaled != 0 THEN quantityChangeScaled ELSE quantityChange * 1000000 END) ELSE 0 END), 0) AS returnedQuantityScaled, "
            + "COALESCE(SUM(CASE WHEN movementType = 'PURCHASE_RETURN' AND (CASE WHEN quantityChangeScaled != 0 THEN quantityChangeScaled ELSE quantityChange * 1000000 END) < 0 THEN -(CASE WHEN quantityChangeScaled != 0 THEN quantityChangeScaled ELSE quantityChange * 1000000 END) ELSE 0 END), 0) AS purchaseReturnedQuantityScaled, "
            + "COALESCE(SUM(CASE WHEN movementType = 'STOCK_ADJUSTMENT' THEN (CASE WHEN quantityChangeScaled != 0 THEN quantityChangeScaled ELSE quantityChange * 1000000 END) ELSE 0 END), 0) AS adjustmentQuantityScaled, "
            + "COALESCE(SUM(CASE WHEN quantityChangeScaled != 0 THEN quantityChangeScaled ELSE quantityChange * 1000000 END), 0) AS netMovementScaled "
            + "FROM stock_movements WHERE itemId = :itemId")
    ItemMovementSummary getItemMovementSummary(String itemId);

    /** Posted source documents only; the original invoice remains the source of a return. */
    @Query("SELECT i.invoiceId AS invoiceId, "
            + "CASE WHEN i.type IN ('SALE_CASH','SALE_CREDIT') THEN 'SALE' "
            + "WHEN i.type = 'PURCHASE' THEN 'PURCHASE' "
            + "WHEN i.type = 'SALE_RETURN' THEN 'SALE_RETURN' "
            + "WHEN i.type = 'PURCHASE_RETURN' THEN 'PURCHASE_RETURN' "
            + "ELSE i.type END AS sourceType, "
            + "CASE WHEN i.type = 'SALE_CASH' THEN 'بيع نقدي' "
            + "WHEN i.type = 'SALE_CREDIT' THEN 'بيع آجل' "
            + "WHEN i.type = 'SALE_RETURN' THEN CASE WHEN original.type = 'SALE_CASH' THEN 'مرتجع بيع نقدي' WHEN original.type = 'SALE_CREDIT' THEN 'مرتجع بيع آجل' ELSE 'مرتجع بيع' END "
            + "WHEN i.type = 'PURCHASE' THEN 'شراء' "
            + "WHEN i.type = 'PURCHASE_RETURN' THEN 'مرتجع شراء' "
            + "WHEN i.type = 'SALE_RETURN_REVERSAL' THEN 'عكس مرتجع بيع' "
            + "WHEN i.type = 'PURCHASE_RETURN_REVERSAL' THEN 'عكس مرتجع شراء' "
            + "ELSE i.type END AS movementLabel, "
            + "CASE WHEN i.type = 'SALE_CASH' THEN 'عميل نقدي' "
            + "WHEN i.type = 'SALE_CREDIT' THEN COALESCE(p.name, 'عميل آجل غير محدد') "
            + "WHEN i.type = 'SALE_RETURN' THEN CASE WHEN original.type = 'SALE_CASH' THEN 'عميل نقدي' ELSE COALESCE(p.name, 'عميل غير محدد') END "
            + "WHEN i.type = 'PURCHASE' THEN COALESCE(p.name, 'مورد غير محدد') "
            + "WHEN i.type = 'PURCHASE_RETURN' THEN COALESCE(p.name, 'مرتجع مورد') "
            + "ELSE COALESCE(p.name, '—') END AS counterpartyName, "
            + "i.issuedAt AS issuedAt, "
            + "CASE WHEN l.baseQuantityScaled > 0 THEN l.baseQuantityScaled "
            + "ELSE l.quantity * 1000000 END AS quantityScaled, "
            + "COALESCE(l.selectedUnitName, '') AS unitName, "
            + "l.unitPrice AS unitPrice, l.lineTotal AS lineTotal, "
            + "i.currencyCode AS currencyCode, NULL AS recordedAt "
            + "FROM invoice_lines l INNER JOIN invoices i ON i.invoiceId = l.invoiceId "
            + "LEFT JOIN business_partners p ON p.partnerId = i.partnerId "
            + "LEFT JOIN invoices original ON original.invoiceId = i.originalInvoiceId "
            + "WHERE l.itemId = :itemId AND i.status = 'POSTED' "
            + "AND i.type IN ('SALE_CASH','SALE_CREDIT','SALE_RETURN','PURCHASE','PURCHASE_RETURN','SALE_RETURN_REVERSAL','PURCHASE_RETURN_REVERSAL') "
            + "ORDER BY i.issuedAt DESC, i.invoiceId DESC")
    List<ItemMovementRow> getItemMovementRows(String itemId);

    /** Opening balances and physical-count adjustments have no invoice line but remain auditable. */
    @Query("SELECT m.referenceId AS referenceId, m.movementType AS movementType, "
            + "m.quantityChangeScaled AS quantityChangeScaled, m.quantityChange AS quantityChange, "
            + "COALESCE(i.type, m.movementType) AS sourceType, "
            + "m.date AS date, CAST(strftime('%s', m.date) AS INTEGER) * 1000 AS issuedAt, "
            + "m.currencyCode AS currencyCode "
            + "FROM stock_movements m LEFT JOIN invoices i ON i.invoiceId = m.referenceId "
            + "WHERE m.itemId = :itemId "
            + "AND m.movementType IN ('OPENING_STOCK','STOCK_ADJUSTMENT','RETURN_REVERSAL') "
            + "ORDER BY m.date DESC, m.movementId DESC")
    List<ItemStockMovementRow> getNonInvoiceItemMovements(String itemId);

    @Query("SELECT COUNT(*) FROM inventory_items WHERE isActive = 1")
    int countActiveItems();
}
