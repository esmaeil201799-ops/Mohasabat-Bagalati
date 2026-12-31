package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class ItemMovementReportTest {
    private static final String DB_NAME = "item-movement-report-test.db";
    private Context context;
    private AppDatabase database;

    @Before public void setUp() throws Exception {
        context = ApplicationProvider.getApplicationContext();
        context.deleteDatabase(DB_NAME);
        AtomicReference<AppDatabase> opened = new AtomicReference<>();
        onWorker(() -> opened.set(AppDatabase.open(context, DB_NAME)));
        database = opened.get();
    }

    @After public void tearDown() throws Exception {
        if (database != null) {
            onWorker(() -> database.close());
        }
        context.deleteDatabase(DB_NAME);
    }

    @Test public void reportSeparatesCashAndCreditSalesAndUsesPostedDocumentsOnly()
            throws Exception {
        InventoryItem item = new InventoryItem();
        item.itemId = "item-report-1";
        item.itemName = "سكر";
        item.currencyCode = "YER";
        item.quantityScaled = 7_000_000L;
        onWorker(() -> database.inventoryDao().insertItem(item));

        BusinessPartner customer = new BusinessPartner();
        customer.partnerId = "customer-report-1";
        customer.name = "أحمد";
        customer.type = BusinessPartner.TYPE_CUSTOMER;
        customer.createdAt = 10L;
        onWorker(() -> database.erpDao().insertPartner(customer));

        insertInvoiceLine("cash-1", "SALE_CASH", null, "POSTED", 2_000_000L, 100L);
        insertInvoiceLine("credit-1", "SALE_CREDIT", customer.partnerId,
                "POSTED", 3_000_000L, 200L);
        insertInvoiceLine("draft-1", "SALE_CREDIT", customer.partnerId,
                "DRAFT", 9_000_000L, 300L);
        addMovement(item.itemId, "SALE", -2_000_000L);
        addMovement(item.itemId, "SALE", -3_000_000L);

        AtomicReference<ItemMovementSummary> summaryRef = new AtomicReference<>();
        AtomicReference<List<ItemMovementRow>> rowsRef = new AtomicReference<>();
        onWorker(() -> {
            summaryRef.set(database.inventoryDao().getItemMovementSummary(item.itemId));
            rowsRef.set(database.inventoryDao().getItemMovementRows(item.itemId));
        });
        ItemMovementSummary summary = summaryRef.get();
        List<ItemMovementRow> rows = rowsRef.get();

        assertEquals(5_000_000L, summary.soldQuantityScaled);
        assertEquals(2, rows.size());
        assertTrue(rows.stream().anyMatch(row -> "بيع نقدي".equals(row.movementLabel)
                && "عميل نقدي".equals(row.counterpartyName)
                && "SALE".equals(row.sourceType)));
        assertTrue(rows.stream().anyMatch(row -> "بيع آجل".equals(row.movementLabel)
                && "أحمد".equals(row.counterpartyName)));
    }

    @Test public void summaryUsesLedgerMovementsAndPreservesSignedAdjustments()
            throws Exception {
        InventoryItem item = new InventoryItem();
        item.itemId = "item-report-2";
        item.itemName = "دقيق";
        item.currencyCode = "YER";
        onWorker(() -> database.inventoryDao().insertItem(item));
        addMovement(item.itemId, "OPENING_STOCK", 10_000_000L);
        addMovement(item.itemId, "PURCHASE", 5_000_000L);
        addMovement(item.itemId, "SALE", -3_000_000L);
        addMovement(item.itemId, "SALE_RETURN", 500_000L);
        addMovement(item.itemId, "PURCHASE_RETURN", -750_000L);
        addMovement(item.itemId, "STOCK_ADJUSTMENT", -250_000L);
        addMovement(item.itemId, "RETURN_REVERSAL", -500_000L);

        AtomicReference<ItemMovementSummary> summaryRef = new AtomicReference<>();
        onWorker(() -> summaryRef.set(
                database.inventoryDao().getItemMovementSummary(item.itemId)));
        ItemMovementSummary summary = summaryRef.get();
        AtomicReference<List<ItemStockMovementRow>> ledgerRef = new AtomicReference<>();
        onWorker(() -> ledgerRef.set(
                database.inventoryDao().getNonInvoiceItemMovements(item.itemId)));

        assertEquals(3, ledgerRef.get().size());
        assertTrue(ledgerRef.get().stream().anyMatch(row -> "OPENING_STOCK".equals(row.movementType)));
        assertTrue(ledgerRef.get().stream().anyMatch(row -> "STOCK_ADJUSTMENT".equals(row.movementType)));
        assertTrue(ledgerRef.get().stream().anyMatch(row -> "RETURN_REVERSAL".equals(row.sourceType)));
        assertEquals(10_000_000L, summary.openingQuantityScaled);
        assertEquals(5_000_000L, summary.purchasedQuantityScaled);
        assertEquals(3_000_000L, summary.soldQuantityScaled);
        assertEquals(500_000L, summary.returnedQuantityScaled);
        assertEquals(750_000L, summary.purchaseReturnedQuantityScaled);
        assertEquals(-250_000L, summary.adjustmentQuantityScaled);
        assertEquals(11_000_000L, summary.netMovementScaled);
    }

    private void insertInvoiceLine(String id, String type, String partnerId,
                                   String status, long quantityScaled, long issuedAt)
            throws Exception {
        Invoice invoice = new Invoice();
        invoice.invoiceId = id;
        invoice.idempotencyKey = "key-" + id;
        invoice.requestFingerprint = "fingerprint-" + id;
        invoice.type = type;
        invoice.partnerId = partnerId;
        invoice.issuedAt = issuedAt;
        invoice.currencyCode = "YER";
        invoice.total = 100L;
        invoice.paid = "SALE_CASH".equals(type) ? 100L : 0L;
        invoice.status = status;
        onWorker(() -> database.erpDao().insertInvoice(invoice));

        InvoiceLine line = new InvoiceLine();
        line.lineId = "line-" + id;
        line.invoiceId = id;
        line.itemId = "item-report-1";
        line.quantity = quantityScaled / QuantityMath.SCALE;
        line.baseQuantityScaled = quantityScaled;
        line.enteredQuantityScaled = quantityScaled;
        line.conversionFactorScaled = QuantityMath.SCALE;
        line.selectedUnitName = "حبة";
        line.unitPrice = 50L;
        line.lineTotal = 100L;
        onWorker(() -> database.erpDao().insertInvoiceLines(Arrays.asList(line)));
    }

    private void addMovement(String itemId, String type, long quantityScaled)
            throws Exception {
        StockMovement movement = new StockMovement();
        movement.movementId = type + "-" + itemId + "-" + java.util.UUID.randomUUID();
        movement.itemId = itemId;
        movement.referenceId = movement.movementId;
        movement.movementType = type;
        movement.quantityChangeScaled = quantityScaled;
        movement.quantityChange = quantityScaled / QuantityMath.SCALE;
        movement.currencyCode = "YER";
        movement.date = "2026-12-31T00:00:00Z";
        onWorker(() -> database.inventoryDao().insertMovement(movement));
    }

    private static void onWorker(Runnable action) throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try { action.run(); } catch (Throwable error) { failure.set(error); }
        }, "ItemMovementReportTest-worker");
        thread.setContextClassLoader(Thread.currentThread().getContextClassLoader());
        thread.start();
        thread.join();
        if (failure.get() != null) throw new AssertionError(failure.get());
    }
}
