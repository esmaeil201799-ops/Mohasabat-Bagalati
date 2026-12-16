package com.esmaeil.groceryapp;

import java.util.List;

/** Computes gross invoice profit from posted invoice and return line snapshots only. */
public final class InvoiceProfitService {
    private final AppDatabase database;

    public InvoiceProfitService(AppDatabase database) {
        this.database = database;
    }

    public InvoiceProfit calculate(String invoiceId) {
        SessionManager.require(database, SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
        Invoice invoice = database.erpDao().getInvoice(invoiceId);
        if (invoice == null || !"POSTED".equals(invoice.status)
                || !("SALE_CASH".equals(invoice.type) || "SALE_CREDIT".equals(invoice.type))) {
            throw new IllegalArgumentException("الربح متاح لفواتير البيع المرحلة فقط");
        }
        long netRevenue = 0;
        long netCost = 0;
        List<InvoiceLine> lines = database.erpDao().getInvoiceLines(invoiceId);
        for (InvoiceLine line : lines) {
            long baseQuantity = line.baseQuantityScaled > 0
                    ? line.baseQuantityScaled
                    : QuantityMath.toScaled(java.math.BigDecimal.valueOf(line.quantity));
            long originalCost = InventoryEngine.valueAtAverageCostScaled(
                    baseQuantity, line.costAtPosting);
            netRevenue = FinancialMath.add(netRevenue, line.lineTotal);
            netCost = FinancialMath.add(netCost, originalCost);
            for (InvoiceLine returned : database.erpDao()
                    .getPostedReturnLinesForOriginalLine(line.lineId)) {
                netRevenue = Math.subtractExact(netRevenue, returned.lineTotal);
                if (returned.restock) {
                    long returnedBase = returned.baseQuantityScaled > 0
                            ? returned.baseQuantityScaled
                            : QuantityMath.toScaled(java.math.BigDecimal.valueOf(returned.quantity));
                    long returnedCost = InventoryEngine.valueAtAverageCostScaled(
                            returnedBase, returned.costAtPosting);
                    netCost = Math.subtractExact(netCost, returnedCost);
                }
            }
        }
        return new InvoiceProfit(invoice.invoiceId, invoice.currencyCode,
                netRevenue, netCost, Math.subtractExact(netRevenue, netCost));
    }

    public static final class InvoiceProfit {
        public final String invoiceId;
        public final String currencyCode;
        public final long netRevenue;
        public final long costOfGoodsSold;
        public final long grossProfit;

        private InvoiceProfit(String invoiceId, String currencyCode, long netRevenue,
                              long costOfGoodsSold, long grossProfit) {
            this.invoiceId = invoiceId;
            this.currencyCode = currencyCode;
            this.netRevenue = netRevenue;
            this.costOfGoodsSold = costOfGoodsSold;
            this.grossProfit = grossProfit;
        }
    }
}
