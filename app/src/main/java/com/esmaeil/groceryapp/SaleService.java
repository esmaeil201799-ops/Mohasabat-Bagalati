package com.esmaeil.groceryapp;

import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Locale;
import java.util.UUID;

public final class SaleService {
    private static final String CASH_ACCOUNT = "system-cash";
    private static final String RECEIVABLES_ACCOUNT = "system-receivables";
    private static final String SALES_ACCOUNT = "system-sales";
    private static final String COGS_ACCOUNT = "system-cost-of-sales";
    private static final String INVENTORY_ACCOUNT = "system-inventory";

    private final AppDatabase database;

    public SaleService(AppDatabase database) {
        this.database = database;
    }

    public Invoice postSale(String itemId, long quantity, boolean onCredit,
                            String customerName, String idempotencyKey) {
        return postSale(itemId, quantity, onCredit, customerName, MoneyCurrency.YER,
                idempotencyKey);
    }

    public Invoice postSale(String itemId, long quantity, boolean onCredit,
                            String customerName, String currencyCode, String idempotencyKey) {
        return postSaleInternal(java.util.Collections.singletonList(
                        new SaleLine(itemId, quantity)), 0, customerName, currencyCode,
                idempotencyKey, !onCredit, null);
    }

    public Invoice postSale(List<SaleLine> lines, long paid, String customerName,
                            String currencyCode, String idempotencyKey) {
        return postSaleInternal(lines, paid, customerName, currencyCode, idempotencyKey, false, null);
    }

    public Invoice postSaleFullyPaid(List<SaleLine> lines, String currencyCode,
                                     String idempotencyKey) {
        return postSaleFullyPaid(lines, null, currencyCode, idempotencyKey);
    }

    /** Posts a fully paid cash sale optionally linked to an existing or newly named customer.
     * The customer link is informational for the invoice; it does not create a receivable. */
    public Invoice postSaleFullyPaid(List<SaleLine> lines, String customerName,
                                     String currencyCode, String idempotencyKey) {
        return postSaleInternal(lines, 0, customerName, currencyCode, idempotencyKey, true, null);
    }

    /** Read-only preflight used by the checkout UI; posting revalidates stock inside its transaction. */
    public long previewSaleTotal(List<SaleLine> lines, String currencyCode) {
        MoneyCurrency.requireSupported(currencyCode);
        if (lines == null || lines.isEmpty()) {
            throw new IllegalArgumentException("أضف صنفاً واحداً على الأقل");
        }
        Map<String, Long> requestedByItem = new HashMap<>();
        long total = 0;
        for (SaleLine line : lines) {
            if (line == null || line.itemId == null || line.quantityScaled <= 0) {
                throw new IllegalArgumentException("سطر البيع غير صالح");
            }
            InventoryItem item = database.inventoryDao().getItem(line.itemId);
            if (item == null || !item.isActive || !currencyCode.equals(item.currencyCode)
                    || item.sellingPrice <= 0 || item.purchasePriceAverage < 0) {
                throw new IllegalArgumentException("الصنف غير نشط أو سعره أو عملته غير صالحة");
            }
            long factor = ItemQuantity.factorFor(database, item, line.selectedUnitId);
            long baseQuantity = QuantityMath.convertToBase(line.quantityScaled, factor);
            requestedByItem.put(item.itemId, Math.addExact(
                    requestedByItem.containsKey(item.itemId) ? requestedByItem.get(item.itemId) : 0L,
                    baseQuantity));
            total = FinancialMath.add(total,
                    QuantityMath.moneyForQuantity(item.sellingPrice, baseQuantity));
        }
        for (Map.Entry<String, Long> request : requestedByItem.entrySet()) {
            InventoryItem item = database.inventoryDao().getItem(request.getKey());
            if (item == null || !item.isActive || item.quantityScaled < request.getValue()) {
                throw new IllegalStateException("المخزون المتاح لا يكفي للصنف "
                        + (item == null ? request.getKey() : item.itemName));
            }
        }
        return total;
    }

    /** Posts a cash sale with an explicit tender and separately referenced change movement. */
    public Invoice postSaleWithCashTender(List<SaleLine> lines, long cashTendered,
                                          String currencyCode, String idempotencyKey) {
        return postSaleWithCashTender(lines, cashTendered, null, currencyCode, idempotencyKey);
    }

    /** Links a fully settled cash sale to a customer without creating a partner receivable. */
    public Invoice postSaleWithCashTender(List<SaleLine> lines, long cashTendered,
                                          String customerName, String currencyCode,
                                          String idempotencyKey) {
        if (cashTendered <= 0) {
            throw new IllegalArgumentException("المبلغ النقدي المستلم يجب أن يكون موجباً");
        }
        return postSaleInternal(lines, 0, customerName, currencyCode, idempotencyKey,
                true, cashTendered);
    }

    private Invoice postSaleInternal(List<SaleLine> lines, long paid, String customerName,
                                     String currencyCode, String idempotencyKey,
                                     boolean payFullAmount, Long cashTendered) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.POST_SALE);
        MoneyCurrency.requireSupported(currencyCode);
        if (lines == null || lines.isEmpty() || paid < 0
                || idempotencyKey == null || idempotencyKey.trim().isEmpty()) {
            throw new IllegalArgumentException("الأصناف والمبلغ ومفتاح العملية مطلوبة");
        }
        List<SaleLine> requestedLines = new ArrayList<>(lines);
        String normalizedCustomer = customerName == null ? "" : customerName.trim();
        String fingerprint = fingerprint(requestedLines, paid, payFullAmount,
                normalizedCustomer, currencyCode) + (cashTendered == null ? "" : "|CASH_TENDER:" + cashTendered);
        Invoice[] result = new Invoice[1];

        database.runInTransaction(() -> {
            Invoice previous = database.erpDao().getInvoiceByIdempotencyKey(idempotencyKey);
            if (previous != null) {
                if (!fingerprint.equals(previous.requestFingerprint)) {
                    throw new IllegalStateException("مفتاح العملية مستخدم لطلب بيع مختلف");
                }
                result[0] = previous;
                return;
            }

            List<InventoryItem> items = new ArrayList<>();
            List<Long> conversionFactors = new ArrayList<>();
            List<Long> baseQuantities = new ArrayList<>();
            Map<String, Long> requestedByItem = new HashMap<>();
            long total = 0;
            long cost = 0;
            boolean requiresBelowCostApproval = false;
            for (SaleLine line : requestedLines) {
                if (line == null || line.itemId == null || line.itemId.trim().isEmpty()
                        || line.quantityScaled <= 0) {
                    throw new IllegalArgumentException(
                            "كل صنف يجب أن يكون فريدًا وذا كمية موجبة");
                }
                InventoryItem item = database.inventoryDao().getItem(line.itemId);
                if (item == null || !item.isActive
                        || !currencyCode.equals(item.currencyCode)) {
                    throw new IllegalArgumentException(
                            "الصنف غير موجود أو عملته لا تطابق عملة البيع");
                }
                long factorScaled = ItemQuantity.factorFor(database, item, line.selectedUnitId);
                long baseQuantityScaled = QuantityMath.convertToBase(line.quantityScaled, factorScaled);
                if (item.sellingPrice <= 0 || item.purchasePriceAverage < 0) {
                    throw new IllegalStateException(
                            "السعر غير صالح أو الكمية المتاحة غير كافية للصنف " + item.itemName);
                }
                if (item.sellingPrice <= item.purchasePriceAverage) {
                    requiresBelowCostApproval = true;
                }
                items.add(item);
                conversionFactors.add(factorScaled);
                baseQuantities.add(baseQuantityScaled);
                Long previouslyRequested = requestedByItem.get(line.itemId);
                requestedByItem.put(line.itemId, Math.addExact(
                        previouslyRequested == null ? 0L : previouslyRequested,
                        baseQuantityScaled));
                total = FinancialMath.add(total,
                        QuantityMath.moneyForQuantity(item.sellingPrice, baseQuantityScaled));
                cost = FinancialMath.add(cost, InventoryEngine.valueAtAverageCostScaled(
                        baseQuantityScaled, item.purchasePriceAverage));
            }

            if (requiresBelowCostApproval) {
                SessionManager.require(database, SessionManager.Permission.APPROVE_BELOW_COST_SALE);
            }

            for (Map.Entry<String, Long> requested : requestedByItem.entrySet()) {
                InventoryItem stockItem = database.inventoryDao().getItem(requested.getKey());
                if (stockItem == null || stockItem.quantityScaled < requested.getValue()) {
                    throw new IllegalStateException("المخزون المتاح لا يكفي للصنف "
                            + (stockItem == null ? requested.getKey() : stockItem.itemName));
                }
            }

            long cashChange = 0;
            long amountPaid = payFullAmount ? total : paid;
            if (cashTendered != null) {
                if (cashTendered < total) {
                    throw new IllegalArgumentException("المبلغ النقدي المستلم أقل من إجمالي الفاتورة");
                }
                cashChange = Math.subtractExact(cashTendered, total);
                amountPaid = total;
                if (cashChange > database.erpDao().getCashBalance(currencyCode)) {
                    throw new IllegalStateException("رصيد الصندوق غير كافٍ لإرجاع الباقي للعميل");
                }
            }
            if (amountPaid > total) {
                throw new IllegalArgumentException("المبلغ المدفوع يتجاوز إجمالي البيع");
            }
            long due = total - amountPaid;
            if (due > 0 && normalizedCustomer.isEmpty()) {
                throw new IllegalArgumentException("اسم العميل مطلوب عند وجود مبلغ آجل");
            }

            long timestamp = System.currentTimeMillis();
            String invoiceId = UUID.randomUUID().toString();
            String partnerId = null;
            if (!normalizedCustomer.isEmpty()) {
                BusinessPartner partner = database.erpDao().getActivePartnerByName(
                        BusinessPartner.TYPE_CUSTOMER, normalizedCustomer);
                if (partner == null) {
                    partner = new BusinessPartner();
                    partner.partnerId = UUID.randomUUID().toString();
                    partner.name = normalizedCustomer;
                    partner.type = BusinessPartner.TYPE_CUSTOMER;
                    partner.createdAt = timestamp;
                    database.erpDao().insertPartner(partner);
                }
                partnerId = partner.partnerId;
                if (due > 0) {
                    new CustomerCreditLimitService(database)
                            .assertCanExtendCredit(partnerId, currencyCode, due);
                }
            }

            CashBox cashBox = amountPaid == 0 ? null
                    : AccountingAccounts.cashBox(database, currencyCode, timestamp);
            String cashAccount = AccountingAccounts.account(database, CASH_ACCOUNT,
                    "الصندوق", "ASSET", currencyCode);
            String receivablesAccount = AccountingAccounts.account(database, RECEIVABLES_ACCOUNT,
                    "ذمم العملاء", "ASSET", currencyCode);
            String salesAccount = AccountingAccounts.account(database, SALES_ACCOUNT,
                    "إيرادات المبيعات", "INCOME", currencyCode);
            String cogsAccount = AccountingAccounts.account(database, COGS_ACCOUNT,
                    "تكلفة البضاعة المباعة", "EXPENSE", currencyCode);
            String inventoryAccount = AccountingAccounts.account(database, INVENTORY_ACCOUNT,
                    "المخزون", "ASSET", currencyCode);

            long debitTotal = FinancialMath.add(total, cost);
            JournalEntry journal = AccountingAccounts.newEntry(database,
                    "ترحيل فاتورة بيع " + invoiceId, "SALE", invoiceId, debitTotal);
            journal.shiftId = cashBox == null ? null : WorkShiftService.findOpenShiftId(
                    database, actor.userId, cashBox.cashBoxId);
            Invoice invoice = new Invoice();
            invoice.invoiceId = invoiceId;
            invoice.idempotencyKey = idempotencyKey;
            invoice.requestFingerprint = fingerprint;
            invoice.type = due == 0 ? "SALE_CASH" : "SALE_CREDIT";
            invoice.partnerId = partnerId;
            invoice.cashBoxId = cashBox == null ? null : cashBox.cashBoxId;
            invoice.journalEntryId = journal.entryId;
            invoice.currencyCode = currencyCode;
            invoice.issuedAt = timestamp;
            invoice.subtotal = total;
            invoice.total = total;
            invoice.paid = amountPaid;
            invoice.paymentStatus = due == 0 ? "PAID"
                    : amountPaid == 0 ? "UNPAID" : "PARTIAL";
            invoice.status = "POSTED";
            new ExchangeRateService(database).snapshotInvoice(
                    invoice.invoiceId, invoice.currencyCode, invoice.issuedAt);
            InvoiceNumberService.assign(database, invoice.type, invoice.invoiceId);
            database.erpDao().insertInvoice(invoice);

            List<InvoiceLine> invoiceLines = new ArrayList<>();
            List<StockMovement> movements = new ArrayList<>();
            Map<String, Long> remainingByItem = new HashMap<>();
            for (int i = 0; i < requestedLines.size(); i++) {
                SaleLine request = requestedLines.get(i);
                InventoryItem item = items.get(i);
                InvoiceLine line = new InvoiceLine();
                line.lineId = UUID.randomUUID().toString();
                line.invoiceId = invoiceId;
                line.itemId = item.itemId;
                long baseQuantityScaled = baseQuantities.get(i);
                long factorScaled = conversionFactors.get(i);
                line.quantity = QuantityMath.wholeUnitsFloor(baseQuantityScaled);
                line.enteredQuantityScaled = request.quantityScaled;
                line.conversionFactorScaled = factorScaled;
                line.baseQuantityScaled = baseQuantityScaled;
                line.selectedUnitId = request.selectedUnitId;
                line.selectedUnitName = request.selectedUnitId == null ? null
                        : database.inventoryDao().getUnitName(request.selectedUnitId);
                line.unitPrice = item.sellingPrice;
                line.costAtPosting = item.purchasePriceAverage;
                line.lineTotal = QuantityMath.moneyForQuantity(item.sellingPrice, baseQuantityScaled);
                invoiceLines.add(line);

                long availableScaled = remainingByItem.containsKey(item.itemId)
                        ? remainingByItem.get(item.itemId) : item.quantityScaled;
                long remainingScaled = QuantityMath.subtractStock(availableScaled, baseQuantityScaled);
                if (database.inventoryDao().decreaseStockScaled(item.itemId,
                        QuantityMath.wholeUnitsFloor(remainingScaled), remainingScaled,
                        baseQuantityScaled) != 1) {
                    throw new IllegalStateException(
                            "تغير المخزون أثناء البيع؛ لم تُحفظ الفاتورة");
                }
                remainingByItem.put(item.itemId, remainingScaled);
                StockMovement movement = new StockMovement();
                movement.movementId = UUID.randomUUID().toString();
                movement.itemId = item.itemId;
                movement.referenceId = invoiceId;
                movement.movementType = "SALE";
                movement.quantityChange = -QuantityMath.wholeUnitsFloor(baseQuantityScaled);
                movement.quantityChangeScaled = -baseQuantityScaled;
                movement.costAtTheTime = item.purchasePriceAverage;
                movement.currencyCode = currencyCode;
                movement.date = AppDateTime.formatUtc(timestamp);
                movements.add(movement);
            }
            database.erpDao().insertInvoiceLines(invoiceLines);
            for (StockMovement movement : movements) {
                database.inventoryDao().insertMovement(movement);
            }

            List<JournalLine> journalLines = new ArrayList<>();
            if (amountPaid > 0) {
                journalLines.add(AccountingAccounts.line(
                        journal.entryId, cashAccount, null, amountPaid, 0));
            }
            if (due > 0) {
                journalLines.add(AccountingAccounts.line(
                        journal.entryId, receivablesAccount, partnerId, due, 0));
            }
            journalLines.add(AccountingAccounts.line(
                    journal.entryId, salesAccount, null, 0, total));
            if (cost > 0) {
                journalLines.add(AccountingAccounts.line(
                        journal.entryId, cogsAccount, null, cost, 0));
                journalLines.add(AccountingAccounts.line(
                        journal.entryId, inventoryAccount, null, 0, cost));
            }
            AccountingEngine.postLines(database, journal, journalLines);

            if (amountPaid > 0) {
                Payment payment = new Payment();
                payment.paymentId = UUID.randomUUID().toString();
                payment.idempotencyKey = "sale-payment:" + idempotencyKey;
                payment.direction = "IN";
                payment.currencyCode = currencyCode;
                payment.invoiceId = invoiceId;
                payment.cashBoxId = cashBox.cashBoxId;
                payment.journalEntryId = journal.entryId;
                payment.amount = amountPaid;
                payment.createdAt = timestamp;
                database.erpDao().insertPayment(payment);

                if (cashTendered == null) {
                    CashMovement cashMovement = new CashMovement();
                    cashMovement.movementId = UUID.randomUUID().toString();
                    cashMovement.cashBoxId = cashBox.cashBoxId;
                    cashMovement.shiftId = journal.shiftId;
                    cashMovement.referenceType = "SALE";
                    cashMovement.referenceId = invoiceId;
                    cashMovement.amount = amountPaid;
                    cashMovement.createdAt = timestamp;
                    database.erpDao().insertCashMovement(cashMovement);
                } else {
                    CashMovement tenderMovement = new CashMovement();
                    tenderMovement.movementId = UUID.randomUUID().toString();
                    tenderMovement.cashBoxId = cashBox.cashBoxId;
                    tenderMovement.shiftId = journal.shiftId;
                    tenderMovement.referenceType = "SALE_TENDER";
                    tenderMovement.referenceId = invoiceId;
                    tenderMovement.amount = cashTendered;
                    tenderMovement.createdAt = timestamp;
                    database.erpDao().insertCashMovement(tenderMovement);
                    if (cashChange > 0) {
                        CashMovement changeMovement = new CashMovement();
                        changeMovement.movementId = UUID.randomUUID().toString();
                        changeMovement.cashBoxId = cashBox.cashBoxId;
                    changeMovement.shiftId = journal.shiftId;
                        changeMovement.referenceType = "SALE_CHANGE";
                        changeMovement.referenceId = invoiceId;
                        changeMovement.amount = -cashChange;
                        changeMovement.createdAt = timestamp;
                        database.erpDao().insertCashMovement(changeMovement);
                    }
                }
            }

            AccountingAccounts.audit(database, actor.userId, "POST", "INVOICE",
                    invoiceId, "اعتماد بيع متعدد الأصناف، " + requestedLines.size()
                            + " صنفًا وإجمالي " + total, timestamp);
            new OutboxService(database).enqueueWithinTransaction("INVOICE", invoiceId,
                    "INVOICE_POSTED", 1, "sale:" + idempotencyKey,
                    "SALE:" + invoiceId + ":" + total + ":" + amountPaid, timestamp);
            result[0] = invoice;
        });
        return result[0];
    }

    private static String fingerprint(List<SaleLine> lines, long paid, boolean payFullAmount,
                                      String customerName, String currencyCode) {
        StringBuilder value = new StringBuilder(currencyCode).append('|')
                .append(payFullAmount ? "FULL" : paid).append('|')
                .append(customerName.toLowerCase(Locale.ROOT));
        for (SaleLine line : lines) {
            if (line == null) {
                value.append("|null");
            } else {
                value.append('|').append(line.itemId).append(':').append(line.quantityScaled)
                        .append(':').append(line.selectedUnitId);
            }
        }
        return value.toString();
    }

    public static final class SaleLine {
        public final String itemId;
        public final long quantity;
        public final long quantityScaled;
        public final String selectedUnitId;

        public SaleLine(String itemId, long quantity) {
            this(itemId, quantity, null);
        }

        private SaleLine(String itemId, long quantity, String selectedUnitId) {
            this.itemId = itemId;
            this.quantity = quantity;
            this.quantityScaled = QuantityMath.toScaled(java.math.BigDecimal.valueOf(quantity));
            this.selectedUnitId = selectedUnitId;
        }

        public SaleLine(String itemId, java.math.BigDecimal quantity, String selectedUnitId) {
            if (quantity == null || quantity.signum() <= 0) {
                throw new IllegalArgumentException("الكمية يجب أن تكون موجبة");
            }
            this.itemId = itemId;
            this.quantity = quantity.longValue();
            this.quantityScaled = QuantityMath.toScaled(quantity);
            this.selectedUnitId = selectedUnitId;
        }
    }
}
