package com.esmaeil.groceryapp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-only partner balances derived exclusively from posted journal lines. */
public final class PartnerBalanceService {
    private final AppDatabase database;

    public PartnerBalanceService(AppDatabase database) {
        if (database == null) throw new IllegalArgumentException("قاعدة البيانات مطلوبة");
        this.database = database;
    }

    /**
     * Positive balance means customer owes the business, or the business owes the supplier.
     * Currency is preserved per account suffix; YER and SAR are never netted together.
     */
    public Map<String, Long> getPostedBalances(String partnerId) {
        SessionManager.require(database, SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
        BusinessPartner partner = database.erpDao().getPartner(partnerId);
        if (partner == null) throw new IllegalArgumentException("العميل أو المورد غير موجود");
        List<PartnerStatementRow> rows = database.erpDao().getPartnerStatementRows(partnerId);
        Map<String, Long> balances = new LinkedHashMap<>();
        for (PartnerStatementRow row : rows) {
            if (!MoneyCurrency.YER.equals(row.currencyCode)
                    && !MoneyCurrency.SAR.equals(row.currencyCode)) continue;
            long movement = balanceMovement(partner.type, row.debit, row.credit);
            long current = balances.containsKey(row.currencyCode)
                    ? balances.get(row.currencyCode) : 0L;
            balances.put(row.currencyCode, FinancialMath.add(current, movement));
        }
        if (!balances.containsKey(MoneyCurrency.YER)) balances.put(MoneyCurrency.YER, 0L);
        if (!balances.containsKey(MoneyCurrency.SAR)) balances.put(MoneyCurrency.SAR, 0L);
        return balances;
    }

    /** Preview signed impact of a proposed journal line without writing or changing balances. */
    public long previewAfter(String partnerId, String currencyCode,
                             long debit, long credit) {
        SessionManager.require(database, SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
        MoneyCurrency.requireSupported(currencyCode);
        if (debit < 0 || credit < 0 || (debit > 0 && credit > 0)) {
            throw new IllegalArgumentException("حركة الرصيد المقترحة غير صالحة");
        }
        BusinessPartner partner = database.erpDao().getPartner(partnerId);
        if (partner == null) throw new IllegalArgumentException("العميل أو المورد غير موجود");
        long current = getPostedBalances(partnerId).get(currencyCode);
        long impact = balanceMovement(partner.type, debit, credit);
        return FinancialMath.add(current, impact);
    }

    static long balanceMovement(String partnerType, long debit, long credit) {
        if (debit < 0 || credit < 0 || (debit > 0 && credit > 0)) {
            throw new IllegalArgumentException("سطر حركة الطرف غير صالح");
        }
        if (BusinessPartner.TYPE_CUSTOMER.equals(partnerType)) {
            return FinancialMath.subtract(debit, credit);
        }
        if (BusinessPartner.TYPE_SUPPLIER.equals(partnerType)) {
            return FinancialMath.subtract(credit, debit);
        }
        throw new IllegalArgumentException("نوع الطرف غير معروف");
    }

    public static String balanceLabel(String partnerType, long signedBalance) {
        boolean customer = BusinessPartner.TYPE_CUSTOMER.equals(partnerType);
        if (!customer && !BusinessPartner.TYPE_SUPPLIER.equals(partnerType)) {
            throw new IllegalArgumentException("نوع الطرف غير معروف");
        }
        if (signedBalance == 0) return "متزن";
        boolean partnerOwes = signedBalance > 0 && customer
                || signedBalance < 0 && !customer;
        return partnerOwes ? "عليه (مدين)" : "له (دائن)";
    }
}
