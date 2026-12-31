package com.esmaeil.groceryapp;

import java.util.Arrays;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.UUID;

public final class PaymentService {
    private final AppDatabase database;

    public PaymentService(AppDatabase database) {
        this.database = database;
    }

    public Payment postCustomerReceipt(String invoiceId, long amount, String idempotencyKey) {
        return postInvoicePayment(invoiceId, amount, idempotencyKey, true, null);
    }

    /** Settles the entire outstanding credit-sale invoice as a cash receipt, preserving its
     * original SALE_CREDIT classification and inventory/cost history. */
    public Payment settleCreditInvoiceAsCash(String invoiceId, String reason, String idempotencyKey) {
        if (reason == null || reason.trim().isEmpty()) {
            throw new IllegalArgumentException("سبب تسوية الفاتورة الآجلة نقداً مطلوب");
        }
        if (idempotencyKey == null || idempotencyKey.trim().isEmpty()) {
            throw new IllegalArgumentException("مفتاح العملية مطلوب");
        }
        // Resolve a completed request before deriving the outstanding balance: after the
        // first successful settlement that balance is zero, but a retry must return the
        // original receipt rather than fail or post a second journal/cash movement.
        Payment previous = database.erpDao().getPaymentByIdempotencyKey(idempotencyKey);
        if (previous != null) {
            if (!invoiceId.equals(previous.invoiceId) || !"IN".equals(previous.direction)) {
                throw new IllegalStateException("مفتاح العملية مستخدم لسند مختلف");
            }
            return previous;
        }
        Invoice invoice = database.erpDao().getInvoice(invoiceId);
        if (invoice == null || !"POSTED".equals(invoice.status)
                || !"SALE_CREDIT".equals(invoice.type) || invoice.partnerId == null) {
            throw new IllegalArgumentException("الفاتورة ليست فاتورة بيع آجلة مرحلة لعميل");
        }
        long outstanding = invoice.total - invoice.paid - invoice.returnedAmount;
        if (outstanding <= 0) {
            throw new IllegalStateException("لا يوجد رصيد مستحق لتسويته نقداً");
        }
        return postInvoicePayment(invoiceId, outstanding, idempotencyKey, true, reason.trim());
    }

    public Payment postSupplierPayment(String invoiceId, long amount, String idempotencyKey) {
        return postInvoicePayment(invoiceId, amount, idempotencyKey, false, null);
    }


    public Payment postCustomerReceiptAcrossInvoices(String partnerId,
            List<InvoiceAllocation> allocations, String currencyCode, String idempotencyKey) {
        return postAcrossInvoices(partnerId, allocations, currencyCode, idempotencyKey, true);
    }

    public Payment postSupplierPaymentAcrossInvoices(String partnerId,
            List<InvoiceAllocation> allocations, String currencyCode, String idempotencyKey) {
        return postAcrossInvoices(partnerId, allocations, currencyCode, idempotencyKey, false);
    }

    private Payment postAcrossInvoices(String partnerId, List<InvoiceAllocation> allocations,
            String currencyCode, String idempotencyKey, boolean receipt) {
        AppUser actor = SessionManager.require(database, receipt
                ? SessionManager.Permission.RECEIVE_PAYMENT : SessionManager.Permission.PAY_SUPPLIER);
        MoneyCurrency.requireSupported(currencyCode);
        if (partnerId == null || partnerId.trim().isEmpty() || allocations == null
                || allocations.isEmpty() || idempotencyKey == null || idempotencyKey.trim().isEmpty()) {
            throw new IllegalArgumentException("الطرف والفواتير والعملة ومفتاح السند مطلوبة");
        }
        String fingerprint = allocationFingerprint(partnerId, allocations, currencyCode, receipt);
        Payment[] result = new Payment[1];
        database.runInTransaction(() -> {
            Payment previous = database.erpDao().getPaymentByIdempotencyKey(idempotencyKey);
            String requestKey = "payment_allocations_request:" + idempotencyKey;
            if (previous != null) {
                if (!fingerprint.equals(database.erpDao().getSetting(requestKey))
                        || !partnerId.equals(previous.partnerId)
                        || !currencyCode.equals(previous.currencyCode)
                        || !(receipt ? "IN" : "OUT").equals(previous.direction)) {
                    throw new IllegalStateException("مفتاح السند مستخدم لتوزيع مختلف");
                }
                result[0] = previous;
                return;
            }
            BusinessPartner partner = database.erpDao().getPartner(partnerId);
            String expectedType = receipt ? BusinessPartner.TYPE_CUSTOMER : BusinessPartner.TYPE_SUPPLIER;
            if (partner == null || !partner.isActive || !expectedType.equals(partner.type)) {
                throw new IllegalArgumentException("العميل أو المورد غير نشط أو نوعه غير مناسب");
            }
            Set<String> seen = new HashSet<>();
            long total = 0;
            for (InvoiceAllocation allocation : allocations) {
                if (allocation == null || allocation.invoiceId == null
                        || allocation.invoiceId.trim().isEmpty() || allocation.amount <= 0
                        || !seen.add(allocation.invoiceId)) {
                    throw new IllegalArgumentException("توزيع السند يحتوي فاتورة مكررة أو مبلغاً غير صالح");
                }
                Invoice invoice = database.erpDao().getInvoice(allocation.invoiceId);
                boolean typeMatches = invoice != null && (receipt
                        ? ("SALE_CASH".equals(invoice.type) || "SALE_CREDIT".equals(invoice.type)
                                || OpeningBalanceService.CUSTOMER_RECEIVABLE.equals(invoice.type))
                        : ("PURCHASE".equals(invoice.type)
                                || OpeningBalanceService.SUPPLIER_PAYABLE.equals(invoice.type)));
                if (!typeMatches || !"POSTED".equals(invoice.status)
                        || !partnerId.equals(invoice.partnerId)
                        || !currencyCode.equals(invoice.currencyCode)) {
                    throw new IllegalArgumentException("الفاتورة غير مرحلة أو لا تتبع الطرف والعملة المحددين");
                }
                long outstanding = invoice.total - invoice.paid - invoice.returnedAmount;
                if (outstanding <= 0 || allocation.amount > outstanding) {
                    throw new IllegalArgumentException("مبلغ التوزيع يتجاوز المستحق في الفاتورة " + invoice.invoiceId);
                }
                total = FinancialMath.add(total, allocation.amount);
            }
            if (total <= 0 || (!receipt && database.erpDao().getCashBalance(currencyCode) < total)) {
                throw new IllegalStateException("المبلغ غير صالح أو رصيد الصندوق غير كافٍ");
            }
            long now = System.currentTimeMillis();
            CashBox cashBox = AccountingAccounts.cashBox(database, currencyCode, now);
            String cashAccount = AccountingAccounts.account(database, "system-cash",
                    "الصندوق", "ASSET", currencyCode);
            String partnerAccount = AccountingAccounts.account(database,
                    receipt ? "system-receivables" : "system-payables",
                    receipt ? "ذمم العملاء" : "ذمم الموردين",
                    receipt ? "ASSET" : "LIABILITY", currencyCode);
            JournalEntry entry = AccountingAccounts.newEntry(database,
                    receipt ? "سند قبض موزع " + idempotencyKey : "سند سداد موزع " + idempotencyKey,
                    receipt ? "RECEIPT" : "SUPPLIER_PAYMENT", idempotencyKey, total);
            entry.shiftId = WorkShiftService.resolveCommonShiftId(
                    WorkShiftService.findOpenShiftId(database, actor.userId, cashBox.cashBoxId));
            List<JournalLine> lines = new ArrayList<>();
            lines.add(AccountingAccounts.line(entry.entryId, cashAccount, null,
                    receipt ? total : 0, receipt ? 0 : total));
            lines.add(AccountingAccounts.line(entry.entryId, partnerAccount, partnerId,
                    receipt ? 0 : total, receipt ? total : 0));

            Payment payment = new Payment();
            payment.paymentId = UUID.randomUUID().toString();
            payment.idempotencyKey = idempotencyKey;
            payment.direction = receipt ? "IN" : "OUT";
            payment.currencyCode = currencyCode;
            payment.partnerId = partnerId;
            payment.cashBoxId = cashBox.cashBoxId;
            payment.journalEntryId = entry.entryId;
            payment.amount = total;
            payment.createdAt = now;
            database.erpDao().insertPayment(payment);

            CashMovement movement = new CashMovement();
            movement.movementId = UUID.randomUUID().toString();
            movement.cashBoxId = cashBox.cashBoxId;
            movement.shiftId = entry.shiftId;
            movement.referenceType = receipt ? "RECEIPT" : "SUPPLIER_PAYMENT";
            movement.referenceId = payment.paymentId;
            movement.amount = receipt ? total : -total;
            movement.createdAt = now;
            database.erpDao().insertCashMovement(movement);

            JSONArray allocationJson = new JSONArray();
            for (InvoiceAllocation allocation : allocations) {
                Invoice invoice = database.erpDao().getInvoice(allocation.invoiceId);
                invoice.paid = FinancialMath.add(invoice.paid, allocation.amount);
                invoice.paymentStatus = invoice.paid >= invoice.total - invoice.returnedAmount
                        ? "PAID" : "PARTIAL";
                if (database.erpDao().updateInvoice(invoice) != 1) {
                    throw new IllegalStateException("تعذر تحديث الفاتورة بعد توزيع السند");
                }
                JSONObject row = new JSONObject();
                try {
                    row.put("invoiceId", allocation.invoiceId);
                    row.put("amount", allocation.amount);
                } catch (JSONException exception) {
                    throw new IllegalStateException("تعذر حفظ تفاصيل تخصيص السند", exception);
                }
                allocationJson.put(row);
            }
            database.erpDao().putSetting("payment_allocations:" + payment.paymentId,
                    allocationJson.toString());
            database.erpDao().putSetting(requestKey, fingerprint);
            AccountingEngine.postLines(database, entry, lines);
            AccountingAccounts.audit(database, actor.userId, "POST", "PAYMENT",
                    payment.paymentId, receipt ? "سند قبض موزع على عدة فواتير"
                            : "سند سداد موزع على عدة فواتير", now);
            new OutboxService(database).enqueueWithinTransaction("PAYMENT", payment.paymentId,
                    "PAYMENT_POSTED", 1, "payment:" + idempotencyKey,
                    (receipt ? "RECEIPT:" : "SUPPLIER_PAYMENT:") + payment.paymentId
                            + ":" + payment.amount, now);
            result[0] = payment;
        });
        return result[0];
    }

    private static String allocationFingerprint(String partnerId, List<InvoiceAllocation> allocations,
                                                 String currency, boolean receipt) {
        StringBuilder value = new StringBuilder(partnerId).append('|').append(currency)
                .append('|').append(receipt);
        for (InvoiceAllocation allocation : allocations) {
            if (allocation == null) {
                value.append("|null");
            } else {
                value.append('|').append(allocation.invoiceId).append(':').append(allocation.amount);
            }
        }
        return value.toString();
    }

    public static final class InvoiceAllocation {
        public final String invoiceId;
        public final long amount;
        public InvoiceAllocation(String invoiceId, long amount) {
            this.invoiceId = invoiceId;
            this.amount = amount;
        }
    }

    public void setSettlementDiscountEnabled(boolean enabled) {
        AppUser actor = SessionManager.require(database,
                SessionManager.Permission.MANAGE_SETTLEMENT_DISCOUNT);
        database.runInTransaction(() -> {
            long now = System.currentTimeMillis();
            database.erpDao().putSetting("settlement_discount_enabled", enabled ? "true" : "false");
            AccountingAccounts.audit(database, actor.userId, "CONFIGURE",
                    "SETTLEMENT_DISCOUNT_POLICY", "global",
                    enabled ? "تفعيل خصم تسوية العميل 2.5%" : "إيقاف خصم تسوية العميل 2.5%", now);
        });
    }

    public void setSettlementDiscountPermission(String userId, boolean granted) {
        AppUser actor = SessionManager.require(database,
                SessionManager.Permission.MANAGE_SETTLEMENT_DISCOUNT);
        if (userId == null || userId.trim().isEmpty()) {
            throw new IllegalArgumentException("المستخدم مطلوب");
        }
        database.runInTransaction(() -> {
            AppUser target = database.erpDao().getAppUser(userId);
            if (target == null || !target.isActive
                    || !(AppUser.ROLE_ACCOUNTANT.equals(target.role)
                    || AppUser.ROLE_CASHIER.equals(target.role))) {
                throw new IllegalArgumentException("يمكن منح الصلاحية لمحاسب أو كاشير نشط فقط");
            }
            long now = System.currentTimeMillis();
            database.erpDao().putSetting("permission:SETTLEMENT_DISCOUNT:" + userId,
                    granted ? "true" : "false");
            AccountingAccounts.audit(database, actor.userId, granted ? "GRANT" : "REVOKE",
                    "USER_PERMISSION", userId,
                    (granted ? "منح" : "سحب") + " صلاحية خصم تسوية العميل 2.5%", now);
        });
    }


    /**
     * Read-only balance preview for a customer receipt or supplier payment.
     * The journal impact is reversed against the partner's existing posted balance.
     */
    public long previewPartnerBalanceAfterInvoicePayment(String invoiceId, long amount) {
        SessionManager.require(database, SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
        if (invoiceId == null || invoiceId.trim().isEmpty() || amount <= 0) {
            throw new IllegalArgumentException("الفاتورة والمبلغ الموجب مطلوبان للمعاينة");
        }
        Invoice invoice = database.erpDao().getInvoice(invoiceId);
        if (invoice == null || !"POSTED".equals(invoice.status) || invoice.partnerId == null
                || !(("SALE_CASH".equals(invoice.type) || "SALE_CREDIT".equals(invoice.type)
                        || OpeningBalanceService.CUSTOMER_RECEIVABLE.equals(invoice.type))
                    || "PURCHASE".equals(invoice.type)
                    || OpeningBalanceService.SUPPLIER_PAYABLE.equals(invoice.type))) {
            throw new IllegalArgumentException("الفاتورة لا تحمل ذمة عميل أو مورد قابلة للسداد");
        }
        long outstanding = Math.subtractExact(
                Math.subtractExact(invoice.total, invoice.paid), invoice.returnedAmount);
        if (amount > outstanding) {
            throw new IllegalArgumentException("مبلغ المعاينة يتجاوز الرصيد المستحق");
        }
        boolean receipt = "SALE_CASH".equals(invoice.type)
                || "SALE_CREDIT".equals(invoice.type)
                || OpeningBalanceService.CUSTOMER_RECEIVABLE.equals(invoice.type);
        return new PartnerBalanceService(database).previewAfter(invoice.partnerId,
                invoice.currencyCode, receipt ? 0 : amount, receipt ? amount : 0);
    }

    /** Read-only preview; the posting method independently revalidates every condition. */
    public long previewCustomerSettlementDiscount(String invoiceId, long cashAmount) {
        if (invoiceId == null || invoiceId.trim().isEmpty() || cashAmount <= 0) {
            return 0;
        }
        Invoice invoice = database.erpDao().getInvoice(invoiceId);
        if (invoice == null || !"POSTED".equals(invoice.status)
                || !("SALE_CREDIT".equals(invoice.type)
                || OpeningBalanceService.CUSTOMER_RECEIVABLE.equals(invoice.type))
                || invoice.partnerId == null
                || !"true".equals(database.erpDao().getSetting("settlement_discount_enabled"))) {
            return 0;
        }
        try {
            SessionManager.require(database, SessionManager.Permission.SETTLEMENT_DISCOUNT);
        } catch (SecurityException denied) {
            return 0;
        }
        long outstanding = invoice.total - invoice.paid - invoice.returnedAmount;
        if (outstanding <= 0 || cashAmount > outstanding) {
            return 0;
        }
        long discount = SettlementDiscountPolicy.calculate(outstanding);
        return discount > 0 && cashAmount == outstanding - discount ? discount : 0;
    }

    private Payment postInvoicePayment(String invoiceId, long amount, String idempotencyKey,
                                       boolean receipt, String creditConversionReason) {
        SessionManager.Permission permission = receipt
                ? SessionManager.Permission.RECEIVE_PAYMENT
                : SessionManager.Permission.PAY_SUPPLIER;
        AppUser actor = SessionManager.require(database, permission);
        if (invoiceId == null || invoiceId.trim().isEmpty() || amount <= 0
                || idempotencyKey == null || idempotencyKey.trim().isEmpty()) {
            throw new IllegalArgumentException("الفاتورة والمبلغ ومفتاح العملية مطلوبة");
        }
        Payment[] result = new Payment[1];
        database.runInTransaction(() -> {
            Payment previous = database.erpDao().getPaymentByIdempotencyKey(idempotencyKey);
            if (previous != null) {
                if (!invoiceId.equals(previous.invoiceId) || previous.amount != amount
                        || !(receipt ? "IN" : "OUT").equals(previous.direction)) {
                    throw new IllegalStateException("مفتاح العملية مستخدم لسند مختلف");
                }
                result[0] = previous;
                return;
            }

            Invoice invoice = database.erpDao().getInvoice(invoiceId);
            if (invoice == null || !"POSTED".equals(invoice.status)
                    || !(receipt ? ("SALE_CASH".equals(invoice.type)
                    || "SALE_CREDIT".equals(invoice.type)
                    || OpeningBalanceService.CUSTOMER_RECEIVABLE.equals(invoice.type))
                    : ("PURCHASE".equals(invoice.type)
                    || OpeningBalanceService.SUPPLIER_PAYABLE.equals(invoice.type)))) {
                throw new IllegalArgumentException("نوع الفاتورة غير مناسب للسند");
            }
            if (invoice.total < 0 || invoice.paid < 0 || invoice.returnedAmount < 0
                    || invoice.paid > invoice.total
                    || invoice.returnedAmount > invoice.total - invoice.paid) {
                throw new IllegalStateException("أرصدة الفاتورة غير متزنة");
            }
            long outstanding = invoice.total - invoice.paid - invoice.returnedAmount;
            if (creditConversionReason != null
                    && (!receipt || !"SALE_CREDIT".equals(invoice.type) || amount != outstanding)) {
                throw new IllegalStateException("تغير رصيد الفاتورة أو تصنيفها؛ أعد مراجعة التسوية");
            }
            if (amount > outstanding) {
                throw new IllegalArgumentException("المبلغ يتجاوز الرصيد المستحق على الفاتورة");
            }
            long settlementDiscount = 0;
            boolean customerCredit = receipt && invoice.partnerId != null
                    && ("SALE_CREDIT".equals(invoice.type)
                    || OpeningBalanceService.CUSTOMER_RECEIVABLE.equals(invoice.type));
            if (customerCredit && "true".equals(database.erpDao().getSetting(
                    "settlement_discount_enabled"))) {
                try {
                    SessionManager.require(database, SessionManager.Permission.SETTLEMENT_DISCOUNT);
                    long eligibleDiscount = SettlementDiscountPolicy.calculate(outstanding);
                    if (eligibleDiscount > 0 && amount == outstanding - eligibleDiscount) {
                        settlementDiscount = eligibleDiscount;
                    }
                } catch (SecurityException ignored) {
                    // No explicit grant: keep this as an ordinary payment without discount.
                }
            }
            long settledAmount = FinancialMath.add(amount, settlementDiscount);
            long timestamp = System.currentTimeMillis();
            if (!receipt && database.erpDao().getCashBalance(invoice.currencyCode) < amount) {
                throw new IllegalStateException("رصيد الصندوق غير كافٍ للسداد");
            }
            CashBox cashBox = AccountingAccounts.cashBox(
                    database, invoice.currencyCode, timestamp);
            String cashAccount = AccountingAccounts.account(database, "system-cash",
                    "الصندوق", "ASSET", invoice.currencyCode);
            String partnerAccount = AccountingAccounts.account(database,
                    receipt ? "system-receivables" : "system-payables",
                    receipt ? "ذمم العملاء" : "ذمم الموردين",
                    receipt ? "ASSET" : "LIABILITY", invoice.currencyCode);
            JournalEntry entry = AccountingAccounts.newEntry(database,
                    receipt ? "سند قبض " + idempotencyKey : "سند سداد " + idempotencyKey,
                    receipt ? "RECEIPT" : "SUPPLIER_PAYMENT", idempotencyKey, settledAmount);
            entry.shiftId = WorkShiftService.resolveCommonShiftId(
                    WorkShiftService.findOpenShiftId(database, actor.userId, cashBox.cashBoxId));
            String entryId = entry.entryId;
            java.util.List<JournalLine> postingLines = new java.util.ArrayList<>();
            postingLines.add(AccountingAccounts.line(entryId, cashAccount, null,
                    receipt ? amount : 0, receipt ? 0 : amount));
            if (settlementDiscount > 0) {
                String discountAccount = AccountingAccounts.account(database,
                        "system-customer-settlement-discounts", "خصم تسوية العملاء",
                        "EXPENSE", invoice.currencyCode);
                postingLines.add(AccountingAccounts.line(entryId, discountAccount, null,
                        settlementDiscount, 0));
            }
            postingLines.add(AccountingAccounts.line(entryId, partnerAccount,
                    invoice.partnerId, receipt ? 0 : settledAmount,
                    receipt ? settledAmount : 0));

            Payment payment = new Payment();
            payment.paymentId = UUID.randomUUID().toString();
            payment.idempotencyKey = idempotencyKey;
            payment.direction = receipt ? "IN" : "OUT";
            payment.currencyCode = invoice.currencyCode;
            payment.invoiceId = invoice.invoiceId;
            payment.partnerId = invoice.partnerId;
            payment.cashBoxId = cashBox.cashBoxId;
            payment.journalEntryId = entryId;
            payment.amount = amount;
            payment.discount = settlementDiscount;
            payment.createdAt = timestamp;
            database.erpDao().insertPayment(payment);

            CashMovement movement = new CashMovement();
            movement.movementId = UUID.randomUUID().toString();
            movement.cashBoxId = cashBox.cashBoxId;
            movement.shiftId = entry.shiftId;
            movement.referenceType = receipt ? "RECEIPT" : "SUPPLIER_PAYMENT";
            movement.referenceId = payment.paymentId;
            movement.amount = receipt ? amount : -amount;
            movement.createdAt = timestamp;
            database.erpDao().insertCashMovement(movement);

            invoice.paid = FinancialMath.add(invoice.paid, settledAmount);
            invoice.paymentStatus = invoice.paid >= invoice.total - invoice.returnedAmount
                    ? "PAID" : "PARTIAL";
            if (database.erpDao().updateInvoice(invoice) != 1) {
                throw new IllegalStateException("تعذر تحديث رصيد الفاتورة");
            }
            AccountingEngine.postLines(database, entry, postingLines);
            AccountingAccounts.audit(database, actor.userId, "POST", "PAYMENT",
                    payment.paymentId, creditConversionReason != null
                            ? "تسوية كاملة لفاتورة بيع آجلة نقداً. السبب: " + creditConversionReason
                            : (receipt
                                    ? (settlementDiscount > 0
                                            ? "سند قبض مع خصم تسوية 2.5%: " + settlementDiscount
                                            : "تسجيل سند قبض")
                                    : "تسجيل سند سداد"), timestamp);
            new OutboxService(database).enqueueWithinTransaction("PAYMENT", payment.paymentId,
                    "PAYMENT_POSTED", 1, "payment:" + idempotencyKey,
                    (receipt ? "RECEIPT:" : "SUPPLIER_PAYMENT:") + payment.paymentId
                            + ":" + payment.amount + ":" + payment.discount, timestamp);
            result[0] = payment;
        });
        return result[0];
    }

    /**
     * Reverses a posted receipt/payment with a new balanced journal entry.
     * A payment can be reversed once; the reason is retained in the audit trail.
     */
    public Payment reversePayment(String paymentId, String reason) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.REVERSE_PAYMENT);
        if (paymentId == null || paymentId.trim().isEmpty()
                || reason == null || reason.trim().isEmpty()) {
            throw new IllegalArgumentException("مرجع السند وسبب العكس مطلوبان");
        }
        final Payment[] result = new Payment[1];
        database.runInTransaction(() -> {
            String reversalKey = "PAYMENT_REVERSAL:" + paymentId;
            Payment previous = database.erpDao().getPaymentByIdempotencyKey(reversalKey);
            if (previous != null) {
                result[0] = previous;
                return;
            }

            Payment original = database.erpDao().getPayment(paymentId);
            if (original == null || original.amount <= 0
                    || !("IN".equals(original.direction) || "OUT".equals(original.direction))) {
                throw new IllegalArgumentException("السند الأصلي غير موجود أو سبق عكسه");
            }
            if (original.invoiceId == null) {
                String allocationData = database.erpDao().getSetting("payment_allocations:" + paymentId);
                if (allocationData == null) {
                    throw new IllegalStateException("السند غير مرتبط بفاتورة مفردة ولا يملك تفاصيل توزيع محفوظة");
                }
                result[0] = reverseAllocatedPayment(original, allocationData, reason.trim(), actor);
                return;
            }
            boolean receipt = "IN".equals(original.direction);
            Invoice invoice = database.erpDao().getInvoice(original.invoiceId);
            boolean matchingInvoiceType = invoice != null && (receipt
                    ? ("SALE_CASH".equals(invoice.type) || "SALE_CREDIT".equals(invoice.type)
                    || OpeningBalanceService.CUSTOMER_RECEIVABLE.equals(invoice.type))
                    : ("PURCHASE".equals(invoice.type)
                    || OpeningBalanceService.SUPPLIER_PAYABLE.equals(invoice.type)));
            JournalEntry originalEntry = original.journalEntryId == null ? null
                    : database.accountDao().getJournalEntry(original.journalEntryId);
            CashMovement originalMovement = database.erpDao().getCashMovementByReference(
                    receipt ? "RECEIPT" : "SUPPLIER_PAYMENT", original.paymentId);
            CashBox originalCashBox = original.cashBoxId == null ? null
                    : database.erpDao().getCashBox(original.cashBoxId);
            long originalSettledAmount = FinancialMath.add(original.amount, original.discount);
            if (!matchingInvoiceType || !"POSTED".equals(invoice.status)
                    || (original.discount > 0 && !receipt)
                    || !java.util.Objects.equals(original.partnerId, invoice.partnerId)
                    || !java.util.Objects.equals(original.currencyCode, invoice.currencyCode)
                    || invoice.paid < originalSettledAmount
                    || originalEntry == null || !originalEntry.isPosted
                    || originalEntry.totalDebit != originalSettledAmount
                    || originalEntry.totalCredit != originalSettledAmount
                    || originalMovement == null || originalCashBox == null
                    || !java.util.Objects.equals(original.currencyCode, originalCashBox.currencyCode)) {
                throw new IllegalStateException("لا يمكن عكس السند بسبب عدم تطابق المستند أو القيد أو الصندوق");
            }
            if (database.erpDao().countLaterPaymentsForInvoice(
                    invoice.invoiceId, original.paymentId, original.createdAt) > 0
                    || database.erpDao().countReturnsForInvoice(invoice.invoiceId) > 0) {
                throw new IllegalStateException("لا يمكن عكس السند لوجود حركة لاحقة على الفاتورة");
            }
            if (receipt && database.erpDao().getCashBalance(original.currencyCode) < original.amount) {
                throw new IllegalStateException("رصيد الصندوق غير كافٍ لعكس سند القبض");
            }
            long timestamp = System.currentTimeMillis();
            String cashAccount = AccountingAccounts.account(database, "system-cash",
                    "الصندوق", "ASSET", original.currencyCode);
            String partnerAccount = AccountingAccounts.account(database,
                    receipt ? "system-receivables" : "system-payables",
                    receipt ? "ذمم العملاء" : "ذمم الموردين",
                    receipt ? "ASSET" : "LIABILITY", original.currencyCode);
            JournalEntry entry = AccountingAccounts.newEntry(database,
                    "عكس سند " + original.paymentId + " — " + reason.trim(),
                    "PAYMENT_REVERSAL", original.paymentId, originalSettledAmount);
            entry.shiftId = WorkShiftService.resolveCommonShiftId(
                    WorkShiftService.findOpenShiftId(database, actor.userId, original.cashBoxId));
            java.util.List<JournalLine> reversalLines = new java.util.ArrayList<>();
            reversalLines.add(AccountingAccounts.line(entry.entryId, cashAccount, null,
                    receipt ? 0 : original.amount, receipt ? original.amount : 0));
            if (original.discount > 0) {
                String discountAccount = AccountingAccounts.account(database,
                        "system-customer-settlement-discounts", "خصم تسوية العملاء",
                        "EXPENSE", original.currencyCode);
                reversalLines.add(AccountingAccounts.line(entry.entryId, discountAccount, null,
                        0, original.discount));
            }
            reversalLines.add(AccountingAccounts.line(entry.entryId, partnerAccount,
                    original.partnerId, receipt ? originalSettledAmount : 0,
                    receipt ? 0 : originalSettledAmount));

            Payment reversal = new Payment();
            reversal.paymentId = UUID.randomUUID().toString();
            reversal.idempotencyKey = reversalKey;
            reversal.direction = receipt ? "REVERSAL_IN" : "REVERSAL_OUT";
            reversal.currencyCode = original.currencyCode;
            reversal.invoiceId = original.invoiceId;
            reversal.partnerId = original.partnerId;
            reversal.cashBoxId = original.cashBoxId;
            reversal.journalEntryId = entry.entryId;
            reversal.amount = original.amount;
            reversal.discount = original.discount;
            reversal.createdAt = timestamp;
            database.erpDao().insertPayment(reversal);

            CashMovement movement = new CashMovement();
            movement.movementId = UUID.randomUUID().toString();
            movement.cashBoxId = original.cashBoxId;
            movement.shiftId = entry.shiftId;
            movement.referenceType = "PAYMENT_REVERSAL";
            movement.referenceId = reversal.paymentId;
            movement.amount = receipt ? -original.amount : original.amount;
            movement.createdAt = timestamp;
            database.erpDao().insertCashMovement(movement);

            invoice.paid -= originalSettledAmount;
            invoice.paymentStatus = invoice.paid >= invoice.total - invoice.returnedAmount
                    ? "PAID" : (invoice.paid > 0 ? "PARTIAL" : "UNPAID");
            if (database.erpDao().updateInvoice(invoice) != 1) {
                throw new IllegalStateException("تعذر تحديث رصيد الفاتورة بعد العكس");
            }
            AccountingEngine.postLines(database, entry, reversalLines);
            AccountingAccounts.audit(database, actor.userId, "REVERSE", "PAYMENT",
                    original.paymentId, "سبب العكس: " + reason.trim()
                            + (original.discount > 0
                                    ? "؛ عكس خصم التسوية: " + original.discount : ""), timestamp);
            new OutboxService(database).enqueueWithinTransaction("PAYMENT", reversal.paymentId,
                    "PAYMENT_REVERSED", 1, "payment-reversal:" + reversalKey,
                    "PAYMENT_REVERSAL:" + original.paymentId + ":" + reversal.amount, timestamp);
            result[0] = reversal;
        });
        return result[0];
    }


    private Payment reverseAllocatedPayment(Payment original, String allocationData,
                                             String reason, AppUser actor) {
        boolean receipt = "IN".equals(original.direction);
        JournalEntry originalEntry = original.journalEntryId == null ? null
                : database.accountDao().getJournalEntry(original.journalEntryId);
        CashMovement originalMovement = database.erpDao().getCashMovementByReference(
                receipt ? "RECEIPT" : "SUPPLIER_PAYMENT", original.paymentId);
        CashBox cashBox = original.cashBoxId == null ? null
                : database.erpDao().getCashBox(original.cashBoxId);
        if (originalEntry == null || !originalEntry.isPosted
                || originalEntry.totalDebit != original.amount
                || originalEntry.totalCredit != original.amount
                || originalMovement == null || cashBox == null
                || !original.currencyCode.equals(cashBox.currencyCode)
                || (receipt && database.erpDao().getCashBalance(original.currencyCode) < original.amount)) {
            throw new IllegalStateException("لا يمكن عكس السند الموزع بسبب عدم تطابق القيد أو الصندوق");
        }
        try {
            JSONArray allocations = new JSONArray(allocationData);
            long allocatedTotal = 0;
            List<Invoice> invoices = new ArrayList<>();
            List<Long> amounts = new ArrayList<>();
            for (int i = 0; i < allocations.length(); i++) {
                JSONObject row = allocations.getJSONObject(i);
                Invoice invoice = database.erpDao().getInvoice(row.getString("invoiceId"));
                long amount = row.getLong("amount");
                if (invoice == null || !"POSTED".equals(invoice.status)
                        || !original.partnerId.equals(invoice.partnerId)
                        || !original.currencyCode.equals(invoice.currencyCode)
                        || amount <= 0 || invoice.paid < amount) {
                    throw new IllegalStateException("تعذر مطابقة توزيع السند مع أرصدة الفواتير");
                }
                invoices.add(invoice);
                amounts.add(amount);
                allocatedTotal = FinancialMath.add(allocatedTotal, amount);
            }
            if (allocatedTotal != original.amount || invoices.isEmpty()) {
                throw new IllegalStateException("إجمالي التوزيع لا يطابق قيمة السند");
            }
            long now = System.currentTimeMillis();
            String cashAccount = AccountingAccounts.account(database, "system-cash",
                    "الصندوق", "ASSET", original.currencyCode);
            String partnerAccount = AccountingAccounts.account(database,
                    receipt ? "system-receivables" : "system-payables",
                    receipt ? "ذمم العملاء" : "ذمم الموردين",
                    receipt ? "ASSET" : "LIABILITY", original.currencyCode);
            JournalEntry entry = AccountingAccounts.newEntry(database,
                    "عكس سند موزع " + original.paymentId + " — " + reason,
                    "PAYMENT_REVERSAL", original.paymentId, original.amount);
            entry.shiftId = WorkShiftService.resolveCommonShiftId(
                    WorkShiftService.findOpenShiftId(database, actor.userId, original.cashBoxId));
            List<JournalLine> lines = new ArrayList<>();
            lines.add(AccountingAccounts.line(entry.entryId, cashAccount, null,
                    receipt ? 0 : original.amount, receipt ? original.amount : 0));
            lines.add(AccountingAccounts.line(entry.entryId, partnerAccount, original.partnerId,
                    receipt ? original.amount : 0, receipt ? 0 : original.amount));

            Payment reversal = new Payment();
            reversal.paymentId = UUID.randomUUID().toString();
            reversal.idempotencyKey = "PAYMENT_REVERSAL:" + original.paymentId;
            reversal.direction = receipt ? "REVERSAL_IN" : "REVERSAL_OUT";
            reversal.currencyCode = original.currencyCode;
            reversal.partnerId = original.partnerId;
            reversal.cashBoxId = original.cashBoxId;
            reversal.journalEntryId = entry.entryId;
            reversal.amount = original.amount;
            reversal.createdAt = now;
            database.erpDao().insertPayment(reversal);

            CashMovement movement = new CashMovement();
            movement.movementId = UUID.randomUUID().toString();
            movement.cashBoxId = original.cashBoxId;
            movement.shiftId = entry.shiftId;
            movement.referenceType = "PAYMENT_REVERSAL";
            movement.referenceId = reversal.paymentId;
            movement.amount = receipt ? -original.amount : original.amount;
            movement.createdAt = now;
            database.erpDao().insertCashMovement(movement);

            for (int i = 0; i < invoices.size(); i++) {
                Invoice invoice = invoices.get(i);
                invoice.paid -= amounts.get(i);
                invoice.paymentStatus = invoice.paid >= invoice.total - invoice.returnedAmount
                        ? "PAID" : (invoice.paid > 0 ? "PARTIAL" : "UNPAID");
                if (database.erpDao().updateInvoice(invoice) != 1) {
                    throw new IllegalStateException("تعذر عكس تخصيص السند على الفاتورة");
                }
            }
            AccountingEngine.postLines(database, entry, lines);
            AccountingAccounts.audit(database, actor.userId, "REVERSE", "PAYMENT",
                    original.paymentId, "عكس سند موزع. السبب: " + reason, now);
            new OutboxService(database).enqueueWithinTransaction("PAYMENT", reversal.paymentId,
                    "PAYMENT_REVERSED", 1, "payment-reversal:" + reversal.idempotencyKey,
                    "PAYMENT_REVERSAL:" + original.paymentId + ":" + reversal.amount, now);
            return reversal;
        } catch (JSONException exception) {
            throw new IllegalStateException("تفاصيل توزيع السند تالفة؛ لم تُعكس العملية", exception);
        }
    }

}
