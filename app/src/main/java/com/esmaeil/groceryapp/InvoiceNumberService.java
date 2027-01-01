package com.esmaeil.groceryapp;

import java.util.Locale;

/** Sequential human-readable invoice references stored in app_settings (Room v14 unchanged). */
public final class InvoiceNumberService {
    private static final String COUNTER_PREFIX = "invoice_sequence:";
    private static final String NUMBER_PREFIX = "invoice_number:";

    private InvoiceNumberService() {}

    /** Must be called from the same Room transaction that inserts the invoice. */
    public static String assign(AppDatabase database, String invoiceType, String invoiceId) {
        if (database == null || invoiceType == null || invoiceId == null || invoiceId.trim().isEmpty()) {
            throw new IllegalArgumentException("بيانات ترقيم المستند غير مكتملة");
        }
        String existing = getNumber(database, invoiceId);
        if (existing != null) return existing;
        String prefix = prefixFor(invoiceType);
        String counterKey = COUNTER_PREFIX + prefix;
        String currentValue = database.erpDao().getSetting(counterKey);
        long current = 0;
        if (currentValue != null) {
            try {
                current = Long.parseLong(currentValue);
                if (current < 0) throw new NumberFormatException("negative");
            } catch (NumberFormatException invalid) {
                throw new IllegalStateException("عداد أرقام المستندات تالف: " + prefix);
            }
        }
        long next = Math.addExact(current, 1L);
        String number = prefix + "-" + String.format(Locale.ROOT, "%08d", next);
        database.erpDao().putSetting(counterKey, Long.toString(next));
        database.erpDao().putSetting(NUMBER_PREFIX + invoiceId, number);
        return number;
    }

    public static String getNumber(AppDatabase database, String invoiceId) {
        if (database == null || invoiceId == null) return null;
        return database.erpDao().getSetting(NUMBER_PREFIX + invoiceId);
    }

    static String prefixFor(String type) {
        if ("SALE_CASH".equals(type) || "SALE_CREDIT".equals(type)) return "SAL";
        if ("PURCHASE".equals(type)) return "PUR";
        if ("SALE_RETURN".equals(type)) return "SRT";
        if ("PURCHASE_RETURN".equals(type)) return "PRT";
        if (OpeningBalanceService.CUSTOMER_RECEIVABLE.equals(type)) return "OBR";
        if (OpeningBalanceService.SUPPLIER_PAYABLE.equals(type)) return "OBP";
        throw new IllegalArgumentException("نوع المستند لا يدعم الترقيم: " + type);
    }
}
