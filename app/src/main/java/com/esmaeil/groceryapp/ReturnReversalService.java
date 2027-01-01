package com.esmaeil.groceryapp;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Reverses a posted sale/purchase return as one Room transaction.
 *
 * Inventory reversals are deliberately conservative: the return must have complete
 * average-cost snapshots and no later stock movement for the affected item. This
 * prevents guessing a historical weighted average or overwriting later stock activity.
 */
public final class ReturnReversalService {
    private final AppDatabase database;

    public ReturnReversalService(AppDatabase database) {
        this.database = database;
    }

    public Invoice reverse(String originalReturnInvoiceId, String reason,
                           String idempotencyKey) {
        AppUser actor = SessionManager.require(database,
                SessionManager.Permission.EXECUTE_POSTING_CORRECTIONS);
        if (originalReturnInvoiceId == null || originalReturnInvoiceId.trim().isEmpty()
                || reason == null || reason.trim().isEmpty()
                || idempotencyKey == null || idempotencyKey.trim().isEmpty()) {
            throw new IllegalArgumentException("المرتجع وسبب العكس ومفتاح منع التكرار مطلوبة");
        }

        Invoice[] result = new Invoice[1];
        database.runInTransaction(() -> {
            ReturnReversal byKey = database.returnReversalDao()
                    .findByIdempotencyKey(idempotencyKey);
            if (byKey != null) {
                if (!originalReturnInvoiceId.equals(byKey.originalReturnInvoiceId)
                        || !reason.trim().equals(byKey.reason)) {
                    throw new IllegalStateException("مفتاح العكس مستخدم لطلب مختلف");
                }
                Invoice existing = database.erpDao().getInvoice(byKey.reversalInvoiceId);
                if (existing == null || !"POSTED".equals(existing.status)) {
                    throw new IllegalStateException("سجل العكس موجود لكن مستند العكس غير مكتمل");
                }
                result[0] = existing;
                return;
            }

            ReturnReversal existingForReturn = database.returnReversalDao()
                    .findByOriginalReturnInvoiceId(originalReturnInvoiceId);
            if (existingForReturn != null) {
                throw new IllegalStateException("تم عكس هذا المرتجع مسبقاً");
            }

            Invoice returned = database.erpDao().getInvoice(originalReturnInvoiceId);
            if (returned == null || !"POSTED".equals(returned.status)
                    || (!"SALE_RETURN".equals(returned.type)
                    && !"PURCHASE_RETURN".equals(returned.type))
                    || returned.originalInvoiceId == null || returned.total <= 0
                    || returned.returnedAmount != 0) {
                throw new IllegalArgumentException("مستند المرتجع غير صالح للعكس");
            }
            String currency = MoneyCurrency.requireSupported(returned.currencyCode);
            Invoice original = database.erpDao().getInvoice(returned.originalInvoiceId);
            if (original == null || !"POSTED".equals(original.status)
                    || !currency.equals(original.currencyCode)
                    || original.returnedAmount < returned.total) {
                throw new IllegalStateException("الفاتورة الأصلية أو رصيد المرتجعات غير متسق");
            }

            JournalEntry postedEntry = database.accountDao()
                    .getJournalEntry(returned.journalEntryId);
            if (postedEntry == null || !postedEntry.isPosted
                    || postedEntry.totalDebit <= 0
                    || postedEntry.totalDebit != postedEntry.totalCredit) {
                throw new IllegalStateException("قيد المرتجع الأصلي غير مرحل أو غير متوازن");
            }
            List<JournalLine> postedLines = database.accountDao()
                    .getJournalLines(postedEntry.entryId);
            if (postedLines == null || postedLines.isEmpty()) {
                throw new IllegalStateException("لا توجد أسطر للقيد الأصلي كي تُعكس");
            }

            long timestamp = System.currentTimeMillis();
            String reversalInvoiceId = UUID.randomUUID().toString();
            String reversalType = "SALE_RETURN".equals(returned.type)
                    ? "SALE_RETURN_REVERSAL" : "PURCHASE_RETURN_REVERSAL";
            String reversalIdempotency = "return-reversal:" + idempotencyKey;

            JournalEntry reversalEntry = AccountingAccounts.newEntry(database,
                    "عكس مرتجع " + originalReturnInvoiceId,
                    reversalType, reversalInvoiceId, postedEntry.totalDebit);
            reversalEntry.shiftId = returned.cashBoxId == null ? null
                    : WorkShiftService.findOpenShiftId(database, actor.userId, returned.cashBoxId);
            reversalEntry.sourceType = "RETURN_REVERSAL";
            reversalEntry.sourceId = originalReturnInvoiceId;
            reversalEntry.referenceNumber = originalReturnInvoiceId;
            if (database.accountDao().updateJournalEntry(reversalEntry) != 1) {
                throw new IllegalStateException("تعذر ربط مصدر قيد العكس");
            }

            Invoice reversalInvoice = new Invoice();
            reversalInvoice.invoiceId = reversalInvoiceId;
            reversalInvoice.idempotencyKey = reversalIdempotency;
            reversalInvoice.requestFingerprint = originalReturnInvoiceId + "|" + reason.trim();
            reversalInvoice.type = reversalType;
            reversalInvoice.partnerId = returned.partnerId;
            reversalInvoice.cashBoxId = returned.cashBoxId;
            reversalInvoice.journalEntryId = reversalEntry.entryId;
            reversalInvoice.originalInvoiceId = returned.invoiceId;
            reversalInvoice.issuedAt = timestamp;
            reversalInvoice.currencyCode = currency;
            reversalInvoice.subtotal = returned.total;
            reversalInvoice.directCosts = returned.directCosts;
            reversalInvoice.discount = returned.discount;
            reversalInvoice.total = returned.total;
            reversalInvoice.paid = returned.paid;
            reversalInvoice.paymentStatus = "REVERSED";
            reversalInvoice.status = "POSTED";

            new ExchangeRateService(database).copyInvoiceSnapshot(
                    returned.invoiceId, reversalInvoice.invoiceId, currency, timestamp);
            database.erpDao().insertInvoice(reversalInvoice);

            reverseStockMovements(returned, reversalInvoice, currency, timestamp);
            reverseCashAndPayment(returned, reversalInvoice, reversalEntry, currency, timestamp);

            List<JournalLine> reversalLines = new ArrayList<>();
            for (JournalLine line : postedLines) {
                JournalLine inverse = AccountingAccounts.line(
                        reversalEntry.entryId, line.accountId, line.partnerId,
                        line.credit, line.debit);
                reversalLines.add(inverse);
            }
            AccountingEngine.postLines(database, reversalEntry, reversalLines);

            original.returnedAmount = Math.subtractExact(original.returnedAmount, returned.total);
            if (original.returnedAmount < 0) {
                throw new IllegalStateException("لا يمكن أن يصبح إجمالي المرتجعات سالباً");
            }
            if (original.returnedAmount >= original.total) {
                original.paymentStatus = "RETURNED";
            } else if (original.paid > 0 || original.returnedAmount > 0) {
                original.paymentStatus = original.paid >= original.total - original.returnedAmount
                        ? "PAID" : "PARTIAL";
            } else {
                original.paymentStatus = original.paid > 0 ? "PAID" : "UNPAID";
            }
            if (database.erpDao().updateInvoice(original) != 1) {
                throw new IllegalStateException("تعذر تحديث رصيد مرتجعات الفاتورة الأصلية");
            }

            ReturnReversal reversal = new ReturnReversal();
            reversal.reversalId = UUID.randomUUID().toString();
            reversal.originalReturnInvoiceId = returned.invoiceId;
            reversal.reversalInvoiceId = reversalInvoice.invoiceId;
            reversal.idempotencyKey = idempotencyKey;
            reversal.reason = reason.trim();
            reversal.actorUserId = actor.userId;
            reversal.createdAt = timestamp;
            database.returnReversalDao().insert(reversal);

            AccountingAccounts.audit(database, actor.userId, "REVERSE",
                    "RETURN_REVERSAL", returned.invoiceId,
                    "عكس المرتجع: " + reason.trim(), timestamp);
            new OutboxService(database).enqueueWithinTransaction("INVOICE", reversalInvoice.invoiceId,
                    "RETURN_REVERSAL_POSTED", 1, "return-reversal:" + idempotencyKey,
                    "RETURN_REVERSAL:" + returned.invoiceId + ":" + reversalInvoice.invoiceId,
                    timestamp);
            result[0] = reversalInvoice;
        });
        return result[0];
    }

    private void reverseStockMovements(Invoice returned, Invoice reversalInvoice,
                                       String currency, long timestamp) {
        List<InvoiceLine> lines = database.erpDao().getInvoiceLines(returned.invoiceId);
        if (lines == null || lines.isEmpty()) {
            throw new IllegalStateException("لا توجد أسطر مرتجع للتحقق من أثر المخزون");
        }
        int expectedMovements = 0;
        for (InvoiceLine line : lines) {
            if ("PURCHASE_RETURN".equals(returned.type) || line.restock) {
                expectedMovements++;
            }
        }
        List<StockMovement> movements = database.inventoryDao()
                .getMovementsByReference(returned.invoiceId);
        if (movements.size() != expectedMovements) {
            throw new IllegalStateException("حركات مخزون المرتجع غير مكتملة؛ أوقف العكس لحماية الرصيد");
        }
        for (StockMovement movement : movements) {
            if (movement.quantityChangeScaled == 0
                    || movement.averageCostBefore == null
                    || movement.averageCostAfter == null
                    || !currency.equals(movement.currencyCode)
                    || database.inventoryDao().countLaterMovementsAfterReference(
                            movement.itemId, returned.invoiceId) != 0) {
                throw new IllegalStateException(
                        "لا يمكن عكس المخزون بأمان: لقطة التكلفة ناقصة أو توجد حركة مخزون لاحقة");
            }
            InventoryItem item = database.inventoryDao().getItem(movement.itemId);
            if (item == null || item.purchasePriceAverage != movement.averageCostAfter) {
                throw new IllegalStateException(
                        "متوسط التكلفة الحالي لا يطابق لقطة المرتجع؛ لم يُغيّر المخزون");
            }
            long reversedQuantity = Math.subtractExact(
                    item.quantityScaled, movement.quantityChangeScaled);
            if (reversedQuantity < 0) {
                throw new IllegalStateException("المخزون الحالي لا يكفي لعكس حركة المرتجع");
            }
            long wholeQuantity = QuantityMath.wholeUnitsFloor(reversedQuantity);
            long restoredAverage = movement.averageCostBefore;
            if (database.inventoryDao().updateStockScaled(item.itemId, wholeQuantity,
                    reversedQuantity, restoredAverage) != 1) {
                throw new IllegalStateException("تعذر استعادة كمية ومتوسط تكلفة المخزون");
            }

            StockMovement inverse = new StockMovement();
            inverse.movementId = UUID.randomUUID().toString();
            inverse.itemId = movement.itemId;
            inverse.referenceId = reversalInvoice.invoiceId;
            inverse.movementType = "RETURN_REVERSAL";
            inverse.quantityChangeScaled = Math.negateExact(movement.quantityChangeScaled);
            inverse.quantityChange = inverse.quantityChangeScaled < 0
                    ? -QuantityMath.wholeUnitsFloor(Math.abs(inverse.quantityChangeScaled))
                    : QuantityMath.wholeUnitsFloor(inverse.quantityChangeScaled);
            inverse.costAtTheTime = movement.costAtTheTime;
            inverse.averageCostBefore = movement.averageCostAfter;
            inverse.averageCostAfter = movement.averageCostBefore;
            inverse.currencyCode = currency;
            inverse.date = AppDateTime.formatUtc(timestamp);
            database.inventoryDao().insertMovement(inverse);
        }
    }

    private void reverseCashAndPayment(Invoice returned, Invoice reversalInvoice,
                                       JournalEntry reversalEntry, String currency,
                                       long timestamp) {
        CashMovement originalMovement = database.erpDao().getCashMovementByReference(
                returned.type, returned.invoiceId);
        Payment originalPayment = database.erpDao().getPaymentByIdempotencyKey(
                ("SALE_RETURN".equals(returned.type) ? "sale-return:" : "purchase-return:")
                        + returned.idempotencyKey);
        if (returned.paid == 0) {
            if (originalMovement != null || originalPayment != null) {
                throw new IllegalStateException("سجل الصندوق/السداد لا يطابق قيمة المرتجع");
            }
            return;
        }
        if (originalMovement == null || originalPayment == null
                || originalMovement.amount == 0
                || Math.abs(originalMovement.amount) != returned.paid
                || originalMovement.amount != ("SALE_RETURN".equals(returned.type)
                ? -returned.paid : returned.paid)
                || originalPayment.amount != returned.paid
                || !currency.equals(originalPayment.currencyCode)
                || !currency.equals(returned.currencyCode)
                || !returned.cashBoxId.equals(originalMovement.cashBoxId)
                || !returned.cashBoxId.equals(originalPayment.cashBoxId)) {
            throw new IllegalStateException("سجل الصندوق أو السداد غير متسق مع المرتجع");
        }

        long inverseAmount = Math.negateExact(originalMovement.amount);
        if (inverseAmount < 0 && database.erpDao()
                .getCashBoxBalance(originalMovement.cashBoxId) < -inverseAmount) {
            throw new IllegalStateException("رصيد الصندوق لا يكفي لعكس حركة المرتجع");
        }

        Payment inversePayment = new Payment();
        inversePayment.paymentId = UUID.randomUUID().toString();
        inversePayment.idempotencyKey = "return-reversal-payment:" + returned.idempotencyKey;
        inversePayment.direction = "OUT".equals(originalPayment.direction) ? "IN" : "OUT";
        inversePayment.currencyCode = currency;
        inversePayment.invoiceId = reversalInvoice.invoiceId;
        inversePayment.partnerId = returned.partnerId;
        inversePayment.cashBoxId = returned.cashBoxId;
        inversePayment.journalEntryId = reversalEntry.entryId;
        inversePayment.amount = returned.paid;
        inversePayment.createdAt = timestamp;
        database.erpDao().insertPayment(inversePayment);

        CashMovement inverseMovement = new CashMovement();
        inverseMovement.movementId = UUID.randomUUID().toString();
        inverseMovement.cashBoxId = originalMovement.cashBoxId;
        inverseMovement.shiftId = reversalEntry.shiftId;
        inverseMovement.referenceType = reversalInvoice.type;
        inverseMovement.referenceId = reversalInvoice.invoiceId;
        inverseMovement.amount = inverseAmount;
        inverseMovement.createdAt = timestamp;
        database.erpDao().insertCashMovement(inverseMovement);
    }
}
