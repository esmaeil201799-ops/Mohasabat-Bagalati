package com.esmaeil.groceryapp;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-only receivable/payable aging derived from posted invoices and their outstanding amounts. */
public final class PartnerAgingService {
    private final AppDatabase database;

    public PartnerAgingService(AppDatabase database) {
        if (database == null) throw new IllegalArgumentException("قاعدة البيانات مطلوبة");
        this.database = database;
    }

    public AgingReport build(long asOfMillis) {
        SessionManager.require(database, SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
        Map<String, AgingTotals> totals = new LinkedHashMap<>();
        totals.put(key(BusinessPartner.TYPE_CUSTOMER, MoneyCurrency.YER),
                new AgingTotals(BusinessPartner.TYPE_CUSTOMER, MoneyCurrency.YER));
        totals.put(key(BusinessPartner.TYPE_CUSTOMER, MoneyCurrency.SAR),
                new AgingTotals(BusinessPartner.TYPE_CUSTOMER, MoneyCurrency.SAR));
        totals.put(key(BusinessPartner.TYPE_SUPPLIER, MoneyCurrency.YER),
                new AgingTotals(BusinessPartner.TYPE_SUPPLIER, MoneyCurrency.YER));
        totals.put(key(BusinessPartner.TYPE_SUPPLIER, MoneyCurrency.SAR),
                new AgingTotals(BusinessPartner.TYPE_SUPPLIER, MoneyCurrency.SAR));

        addInvoices(totals, database.erpDao().getOutstandingInvoicesByTypes(
                Arrays.asList("SALE_CREDIT")), BusinessPartner.TYPE_CUSTOMER, asOfMillis);
        addInvoices(totals, database.erpDao().getOutstandingInvoicesByTypes(
                Arrays.asList("PURCHASE")), BusinessPartner.TYPE_SUPPLIER, asOfMillis);
        return new AgingReport(totals);
    }

    private static void addInvoices(Map<String, AgingTotals> totals, List<Invoice> invoices,
                                    String partnerType, long asOfMillis) {
        for (Invoice invoice : invoices) {
            long outstanding = outstandingAmount(invoice);
            if (outstanding <= 0 || !totals.containsKey(key(partnerType, invoice.currencyCode))) continue;
            long ageDays = ageDays(invoice.issuedAt, asOfMillis);
            AgingTotals bucket = totals.get(key(partnerType, invoice.currencyCode));
            int index = bucketIndex(ageDays);
            bucket.amounts[index] = FinancialMath.add(bucket.amounts[index], outstanding);
            bucket.invoiceCounts[index]++;
            bucket.total = FinancialMath.add(bucket.total, outstanding);
        }
    }

    static long outstandingAmount(Invoice invoice) {
        if (invoice == null || !"POSTED".equals(invoice.status)) return 0;
        long remaining = Math.subtractExact(invoice.total, invoice.paid);
        remaining = Math.subtractExact(remaining, invoice.returnedAmount);
        return Math.max(0L, remaining);
    }

    static long ageDays(long issuedAt, long asOfMillis) {
        if (issuedAt < 0 || asOfMillis < 0) throw new IllegalArgumentException("التاريخ غير صالح");
        if (issuedAt >= asOfMillis) return 0;
        return (asOfMillis - issuedAt) / 86_400_000L;
    }

    static int bucketIndex(long ageDays) {
        if (ageDays < 0) throw new IllegalArgumentException("عمر الدين غير صالح");
        if (ageDays <= 30) return 0;
        if (ageDays <= 60) return 1;
        if (ageDays <= 90) return 2;
        return 3;
    }

    private static String key(String partnerType, String currencyCode) {
        return partnerType + ":" + currencyCode;
    }

    public static final class AgingTotals {
        public final String partnerType;
        public final String currencyCode;
        public final long[] amounts = new long[4];
        public final int[] invoiceCounts = new int[4];
        public long total;

        private AgingTotals(String partnerType, String currencyCode) {
            this.partnerType = partnerType;
            this.currencyCode = currencyCode;
        }
    }

    public static final class AgingReport {
        public final List<AgingTotals> rows;
        private AgingReport(Map<String, AgingTotals> totals) {
            rows = java.util.Collections.unmodifiableList(
                    new java.util.ArrayList<>(totals.values()));
        }
    }
}
