package com.esmaeil.groceryapp;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class ReturnService {
    private final AppDatabase database;

    public ReturnService(AppDatabase database) {
        this.database = database;
    }

    public Invoice returnSale(String originalInvoiceId, List<ReturnLine> lines,
                              String idempotencyKey) {
        return returnInvoice(originalInvoiceId, lines, idempotencyKey, true);
    }

    public Invoice returnPurchase(String originalInvoiceId, List<ReturnLine> lines,
                                  String idempotencyKey) {
        return returnInvoice(originalInvoiceId, lines, idempotencyKey, false);
    }

    private Invoice returnInvoice(String originalInvoiceId, List<ReturnLine> requestedLines,
                                  String idempotencyKey, boolean saleReturn) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.POST_RETURN);
        if (originalInvoiceId == null || originalInvoiceId.trim().isEmpty()
                || requestedLines == null || requestedLines.isEmpty()
                || idempotencyKey == null || idempotencyKey.trim().isEmpty()) {
            throw new IllegalArgumentException("الفاتورة والأسطر ومفتاح العملية مطلوبة");
        }
        String fingerprint = fingerprint(originalInvoiceId, requestedLines, saleReturn);
        Invoice[] result = new Invoice[1];
        database.runInTransaction(() -> {
            Invoice duplicate = database.erpDao().getInvoiceByIdempotencyKey(idempotencyKey);
            if (duplicate != null) {
                if (!fingerprint.equals(duplicate.requestFingerprint)) {
                    throw new IllegalStateException("مفتاح العملية مستخدم لمرتجع مختلف");
                }
                result[0] = duplicate;
                return;
            }
            Invoice original = database.erpDao().getInvoice(originalInvoiceId);
            if (original == null || !"POSTED".equals(original.status)
                    || (saleReturn && !("SALE_CASH".equals(original.type)
                    || "SALE_CREDIT".equals(original.type)))
                    || (!saleReturn && !"PURCHASE".equals(original.type))
                    || original.originalInvoiceId != null) {
                throw new IllegalArgumentException("الفاتورة الأصلية غير صالحة لهذا المرتجع");
            }
            String currency = MoneyCurrency.requireSupported(original.currencyCode);
            long timestamp = System.currentTimeMillis();
            Set<String> seen = new HashSet<>();
            long total = 0;
            long inventoryValueChange = 0;
            List<InvoiceLine> returnLines = new ArrayList<>();
            List<StockMovement> movements = new ArrayList<>();

            for (ReturnLine request : requestedLines) {
                if (request == null || request.originalLineId == null
                        || request.originalLineId.trim().isEmpty() || request.quantityScaled <= 0
                        || !seen.add(request.originalLineId)) {
                    throw new IllegalArgumentException("أسطر المرتجع غير صالحة أو مكررة");
                }
                InvoiceLine originalLine = database.erpDao()
                        .getInvoiceLine(request.originalLineId);
                if (originalLine == null || !originalInvoiceId.equals(originalLine.invoiceId)) {
                    throw new IllegalArgumentException("سطر المرتجع لا يتبع الفاتورة الأصلية");
                }
                long originalBaseScaled = originalLine.baseQuantityScaled > 0
                        ? originalLine.baseQuantityScaled
                        : QuantityMath.toScaled(java.math.BigDecimal.valueOf(originalLine.quantity));
                long returnedBefore = database.erpDao()
                        .getReturnedQuantityScaled(originalLine.lineId);
                InventoryItem item = database.inventoryDao().getItem(originalLine.itemId);
                if (item == null || !currency.equals(item.currencyCode)) {
                    throw new IllegalStateException("الصنف أو عملته لا تطابق بيانات الفاتورة");
                }
                long factorScaled = ItemQuantity.factorFor(database, item, request.selectedUnitId);
                long returnedBaseScaled = QuantityMath.convertToBase(request.quantityScaled, factorScaled);
                if (Math.addExact(returnedBefore, returnedBaseScaled) > originalBaseScaled) {
                    throw new IllegalArgumentException("الكمية المرتجعة تتجاوز الكمية الأصلية المتبقية");
                }
                if (!saleReturn && request.restock) {
                    throw new IllegalArgumentException(
                            "مرتجع الشراء يخرج الصنف من مخزون المتجر ولا يُعاد تخزينه");
                }
                long returnedValueBefore = database.erpDao().getReturnedLineTotal(originalLine.lineId);
                long lineValue = incrementalLineValue(originalLine, returnedBaseScaled,
                        returnedBefore, returnedValueBefore, originalBaseScaled);
                total = FinancialMath.add(total, lineValue);

                InvoiceLine returnLine = new InvoiceLine();
                returnLine.lineId = UUID.randomUUID().toString();
                returnLine.invoiceId = "pending";
                returnLine.originalLineId = originalLine.lineId;
                returnLine.itemId = originalLine.itemId;
                returnLine.quantity = QuantityMath.wholeUnitsFloor(returnedBaseScaled);
                returnLine.enteredQuantityScaled = request.quantityScaled;
                returnLine.conversionFactorScaled = factorScaled;
                returnLine.baseQuantityScaled = returnedBaseScaled;
                returnLine.selectedUnitId = request.selectedUnitId;
                returnLine.selectedUnitName = request.selectedUnitId == null ? null
                        : database.inventoryDao().getUnitName(request.selectedUnitId);
                returnLine.unitPrice = originalLine.unitPrice;
                returnLine.transportPerUnit = originalLine.transportPerUnit;
                returnLine.costAtPosting = originalLine.costAtPosting;
                returnLine.lineTotal = lineValue;
                returnLine.restock = saleReturn && request.restock;
                returnLines.add(returnLine);

                if (saleReturn && request.restock) {
                    long oldValue = InventoryEngine.valueAtAverageCostScaled(
                            item.quantityScaled, item.purchasePriceAverage);
                    long newQuantityScaled = Math.addExact(item.quantityScaled, returnedBaseScaled);
                    long newQuantity = QuantityMath.wholeUnitsFloor(newQuantityScaled);
                    long newAverage = InventoryEngine.calculateNewWeightedAverageScaled(
                            item.quantityScaled, item.purchasePriceAverage,
                            returnedBaseScaled, originalLine.costAtPosting, 0);
                    long newValue = InventoryEngine.valueAtAverageCostScaled(
                            newQuantityScaled, newAverage);
                    long increase = newValue - oldValue;
                    inventoryValueChange = FinancialMath.add(inventoryValueChange, increase);
                    if (database.inventoryDao().updateStockScaled(
                            item.itemId, newQuantity, newQuantityScaled, newAverage) != 1) {
                        throw new IllegalStateException("تعذر إعادة الصنف إلى المخزون");
                    }
                    StockMovement movement = stockMovement(item, returnedBaseScaled,
                            currency, timestamp);
                    movement.costAtTheTime = originalLine.costAtPosting;
                    movement.averageCostBefore = item.purchasePriceAverage;
                    movement.averageCostAfter = newAverage;
                    movements.add(movement);
                } else if (!saleReturn) {
                    if (item.quantityScaled < returnedBaseScaled) {
                        throw new IllegalStateException("المخزون الحالي لا يكفي لإرجاع الصنف للمورد");
                    }
                    long oldValue = InventoryEngine.valueAtAverageCostScaled(
                            item.quantityScaled, item.purchasePriceAverage);
                    long newQuantityScaled = QuantityMath.subtractStock(
                            item.quantityScaled, returnedBaseScaled);
                    long newQuantity = QuantityMath.wholeUnitsFloor(newQuantityScaled);
                    long newAverage = newQuantityScaled == 0 ? 0 : item.purchasePriceAverage;
                    long newValue = InventoryEngine.valueAtAverageCostScaled(
                            newQuantityScaled, newAverage);
                    inventoryValueChange = FinancialMath.add(
                            inventoryValueChange, oldValue - newValue);
                    if (database.inventoryDao().updateStockScaled(
                            item.itemId, newQuantity, newQuantityScaled, newAverage) != 1) {
                        throw new IllegalStateException("تعذر خصم الصنف المرتجع للمورد");
                    }
                    StockMovement movement = stockMovement(item, -returnedBaseScaled,
                            currency, timestamp);
                    movement.movementType = "PURCHASE_RETURN";
                    movement.averageCostBefore = item.purchasePriceAverage;
                    movement.averageCostAfter = newAverage;
                    movements.add(movement);
                }
            }
            if (total <= 0) {
                throw new IllegalArgumentException("قيمة المرتجع يجب أن تكون موجبة");
            }
            if (original.total < 0 || original.paid < 0 || original.returnedAmount < 0
                    || original.paid > original.total
                    || original.returnedAmount > original.total) {
                throw new IllegalStateException("رصيد الفاتورة الأصلية غير متزن");
            }
            // Returned value can exceed the original receivable when the customer
            // already paid; the excess is refunded from cash (or credited to the customer).
            long outstanding = Math.max(0L,
                    original.total - original.paid - original.returnedAmount);
            long partnerAdjustment = Math.min(total, outstanding);
            long cashAmount = total - partnerAdjustment;
            long customerCreditAmount = 0;
            if (saleReturn) {
                long availableCash = Math.max(0L, database.erpDao().getCashBalance(currency));
                if (cashAmount > availableCash) {
                    if (original.partnerId == null) {
                        throw new IllegalStateException(
                                "رصيد الصندوق لا يكفي؛ اربط الفاتورة بعميل لتسجيل الفائض رصيداً له");
                    }
                    customerCreditAmount = cashAmount - availableCash;
                    cashAmount = availableCash;
                }
            }

            CashBox cashBox = cashAmount > 0
                    ? AccountingAccounts.cashBox(database, currency, timestamp) : null;
            String invoiceId = UUID.randomUUID().toString();
            Invoice returnInvoice = new Invoice();
            returnInvoice.invoiceId = invoiceId;
            returnInvoice.idempotencyKey = idempotencyKey;
            returnInvoice.requestFingerprint = fingerprint;
            returnInvoice.type = saleReturn ? "SALE_RETURN" : "PURCHASE_RETURN";
            returnInvoice.originalInvoiceId = originalInvoiceId;
            returnInvoice.partnerId = original.partnerId;
            returnInvoice.cashBoxId = cashBox == null ? null : cashBox.cashBoxId;
            returnInvoice.issuedAt = timestamp;
            returnInvoice.currencyCode = currency;
            returnInvoice.subtotal = total;
            returnInvoice.total = total;
            returnInvoice.paid = cashAmount;
            returnInvoice.paymentStatus = customerCreditAmount > 0
                    ? "CREDIT_BALANCE" : "PAID";
            returnInvoice.status = "POSTED";

            String partnerAccount = AccountingAccounts.account(database,
                    saleReturn ? "system-receivables" : "system-payables",
                    saleReturn ? "ذمم العملاء" : "ذمم الموردين",
                    saleReturn ? "ASSET" : "LIABILITY", currency);
            String cashAccount = cashAmount == 0 ? null
                    : AccountingAccounts.account(database, "system-cash",
                            "الصندوق", "ASSET", currency);
            String differenceAccount = AccountingAccounts.account(database,
                    saleReturn ? "system-sales-returns" : "system-purchase-return-difference",
                    saleReturn ? "مردودات المبيعات" : "فروق مردودات المشتريات",
                    "EXPENSE", currency);
            long entryAmount = saleReturn
                    ? FinancialMath.add(total, inventoryValueChange)
                    : Math.max(total, inventoryValueChange);
            JournalEntry entry = AccountingAccounts.newEntry(database,
                    "مرتجع " + invoiceId, returnInvoice.type, invoiceId, entryAmount);
            entry.shiftId = cashBox == null ? null : WorkShiftService.findOpenShiftId(
                    database, actor.userId, cashBox.cashBoxId);
            returnInvoice.journalEntryId = entry.entryId;
            for (InvoiceLine line : returnLines) {
                line.invoiceId = invoiceId;
            }
            new ExchangeRateService(database).copyInvoiceSnapshot(
                    original.invoiceId, returnInvoice.invoiceId,
                    returnInvoice.currencyCode, returnInvoice.issuedAt);
            InvoiceNumberService.assign(database, returnInvoice.type, returnInvoice.invoiceId);
            database.erpDao().insertInvoice(returnInvoice);
            database.erpDao().insertInvoiceLines(returnLines);
            for (StockMovement movement : movements) {
                movement.referenceId = invoiceId;
                database.inventoryDao().insertMovement(movement);
            }
            List<JournalLine> journalLines = new ArrayList<>();
            if (saleReturn) {
                journalLines.add(AccountingAccounts.line(
                        entry.entryId, differenceAccount, null, total, 0));
                long partnerCredit = FinancialMath.add(
                        partnerAdjustment, customerCreditAmount);
                if (partnerCredit > 0) {
                    journalLines.add(AccountingAccounts.line(
                            entry.entryId, partnerAccount, original.partnerId,
                            0, partnerCredit));
                }
                if (cashAmount > 0) {
                    journalLines.add(AccountingAccounts.line(
                            entry.entryId, cashAccount, null, 0, cashAmount));
                }
                if (inventoryValueChange > 0) {
                    String inventoryAccount = AccountingAccounts.account(database,
                            "system-inventory", "المخزون", "ASSET", currency);
                    String cogsAccount = AccountingAccounts.account(database,
                            "system-cost-of-sales", "تكلفة البضاعة المباعة", "EXPENSE", currency);
                    journalLines.add(AccountingAccounts.line(
                            entry.entryId, inventoryAccount, null, inventoryValueChange, 0));
                    journalLines.add(AccountingAccounts.line(
                            entry.entryId, cogsAccount, null, 0, inventoryValueChange));
                }
            } else {
                if (partnerAdjustment > 0) {
                    journalLines.add(AccountingAccounts.line(
                            entry.entryId, partnerAccount, original.partnerId,
                            partnerAdjustment, 0));
                }
                if (cashAmount > 0) {
                    journalLines.add(AccountingAccounts.line(
                            entry.entryId, cashAccount, null, cashAmount, 0));
                }
                String inventoryAccount = AccountingAccounts.account(database,
                        "system-inventory", "المخزون", "ASSET", currency);
                if (inventoryValueChange > 0) {
                    journalLines.add(AccountingAccounts.line(
                            entry.entryId, inventoryAccount, null, 0, inventoryValueChange));
                }
                long difference = Math.abs(total - inventoryValueChange);
                if (difference > 0) {
                    journalLines.add(AccountingAccounts.line(entry.entryId, differenceAccount,
                            null, inventoryValueChange > total ? difference : 0,
                            total > inventoryValueChange ? difference : 0));
                }
            }
            if (saleReturn && cashAmount > 0) {
                new WorkShiftService(database).assertRefundAvailable(cashBox.cashBoxId, cashAmount);
            }
            if (cashAmount > 0) {
                Payment payment = new Payment();
                payment.paymentId = UUID.randomUUID().toString();
                payment.idempotencyKey = (saleReturn ? "sale-return:" : "purchase-return:")
                        + idempotencyKey;
                payment.direction = saleReturn ? "OUT" : "IN";
                payment.currencyCode = currency;
                payment.invoiceId = invoiceId;
                payment.partnerId = original.partnerId;
                payment.cashBoxId = cashBox.cashBoxId;
                payment.journalEntryId = entry.entryId;
                payment.amount = cashAmount;
                payment.createdAt = timestamp;
                database.erpDao().insertPayment(payment);

                CashMovement cashMovement = new CashMovement();
                cashMovement.movementId = UUID.randomUUID().toString();
                cashMovement.cashBoxId = cashBox.cashBoxId;
                cashMovement.shiftId = entry.shiftId;
                cashMovement.referenceType = returnInvoice.type;
                cashMovement.referenceId = invoiceId;
                cashMovement.amount = saleReturn ? -cashAmount : cashAmount;
                cashMovement.createdAt = timestamp;
                database.erpDao().insertCashMovement(cashMovement);
            }
            original.returnedAmount = FinancialMath.add(original.returnedAmount, total);
            if (original.returnedAmount >= original.total) {
                original.paymentStatus = "RETURNED";
            } else if (original.paid > 0 || original.returnedAmount > 0) {
                original.paymentStatus = original.paid
                        >= original.total - original.returnedAmount
                        ? "PAID" : "PARTIAL";
            }
            database.erpDao().updateInvoice(original);
            AccountingEngine.postLines(database, entry, journalLines);
            AccountingAccounts.audit(database, actor.userId, "POST", returnInvoice.type,
                    invoiceId, "اعتماد مرتجع " + originalInvoiceId, timestamp);
            result[0] = returnInvoice;
        });
        return result[0];
    }

    private static StockMovement stockMovement(InventoryItem item, long quantityScaled,
                                               String currency, long timestamp) {
        StockMovement movement = new StockMovement();
        movement.movementId = UUID.randomUUID().toString();
        movement.itemId = item.itemId;
        movement.movementType = "SALE_RETURN";
        movement.quantityChange = quantityScaled < 0
                ? -QuantityMath.wholeUnitsFloor(Math.abs(quantityScaled))
                : QuantityMath.wholeUnitsFloor(quantityScaled);
        movement.quantityChangeScaled = quantityScaled;
        movement.costAtTheTime = item.purchasePriceAverage;
        movement.currencyCode = currency;
        movement.date = AppDateTime.formatUtc(timestamp);
        return movement;
    }

    private static long incrementalLineValue(InvoiceLine original, long quantityScaled,
                                             long returnedBeforeScaled, long returnedValueBefore,
                                             long originalBaseScaled) {
        long returnedAfter = Math.addExact(returnedBeforeScaled, quantityScaled);
        long valueAfter = roundRatio(original.lineTotal, returnedAfter, originalBaseScaled);
        return valueAfter - returnedValueBefore;
    }

    private static long roundRatio(long amount, long numerator, long denominator) {
        BigInteger[] result = BigInteger.valueOf(amount).multiply(BigInteger.valueOf(numerator))
                .divideAndRemainder(BigInteger.valueOf(denominator));
        if (result[1].shiftLeft(1).compareTo(BigInteger.valueOf(denominator)) >= 0) {
            result[0] = result[0].add(BigInteger.ONE);
        }
        return FinancialMath.exactLong(result[0]);
    }

    private static String fingerprint(String originalId, List<ReturnLine> lines,
                                      boolean saleReturn) {
        StringBuilder value = new StringBuilder(originalId).append('|').append(saleReturn);
        for (ReturnLine line : lines) {
            if (line == null) {
                value.append("|null");
            } else {
                value.append('|').append(line.originalLineId).append(':')
                        .append(line.quantityScaled).append(':').append(line.selectedUnitId)
                        .append(':').append(line.restock);
            }
        }
        return value.toString();
    }

    public static final class ReturnLine {
        public final String originalLineId;
        public final long quantity;
        public final long quantityScaled;
        public final String selectedUnitId;
        public final boolean restock;

        public ReturnLine(String originalLineId, long quantity, boolean restock) {
            this(originalLineId, quantity, null, restock);
        }

        private ReturnLine(String originalLineId, long quantity, String selectedUnitId,
                           boolean restock) {
            this.originalLineId = originalLineId;
            this.quantity = quantity;
            this.quantityScaled = QuantityMath.toScaled(java.math.BigDecimal.valueOf(quantity));
            this.selectedUnitId = selectedUnitId;
            this.restock = restock;
        }

        public ReturnLine(String originalLineId, java.math.BigDecimal quantity,
                          String selectedUnitId, boolean restock) {
            if (quantity == null || quantity.signum() <= 0) {
                throw new IllegalArgumentException("الكمية يجب أن تكون موجبة");
            }
            this.originalLineId = originalLineId;
            this.quantity = quantity.longValue();
            this.quantityScaled = QuantityMath.toScaled(quantity);
            this.selectedUnitId = selectedUnitId;
            this.restock = restock;
        }
    }
}
