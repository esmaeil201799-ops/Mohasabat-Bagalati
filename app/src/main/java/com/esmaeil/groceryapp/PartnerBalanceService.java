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

    /**
     * Returns the partner's per-currency balance immediately before and after a posted entry.
     * All partner lines in the same journal entry are applied as one movement group.
     */
    public PartnerBalanceSnapshot getSnapshotAtEntry(String partnerId, String entryId) {
        SessionManager.require(database, SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
        BusinessPartner partner = database.erpDao().getPartner(partnerId);
        if (partner == null) throw new IllegalArgumentException("العميل أو المورد غير موجود");
        if (entryId == null || entryId.trim().isEmpty()) {
            throw new IllegalArgumentException("مرجع القيد مطلوب لحساب الرصيد");
        }
        JournalEntry targetEntry = database.accountDao().getJournalEntry(entryId);
        if (targetEntry == null || !targetEntry.isPosted || targetEntry.date == null) {
            throw new IllegalStateException("القيد المطلوب غير موجود أو غير مرحّل");
        }
        return calculateSnapshot(partner.type,
                database.erpDao().getPartnerStatementRows(partnerId),
                targetEntry.entryId, targetEntry.date);
    }

    static PartnerBalanceSnapshot calculateSnapshot(String partnerType,
                                                       List<PartnerStatementRow> rows,
                                                       String targetEntryId) {
        String targetDate = null;
        if (rows != null) {
            for (PartnerStatementRow row : rows) {
                if (targetEntryId != null && targetEntryId.equals(row.entryId)) {
                    targetDate = row.date;
                    break;
                }
            }
        }
        if (targetDate == null) {
            throw new IllegalStateException("تاريخ القيد غير متاح لتحديد الرصيد التاريخي");
        }
        return calculateSnapshot(partnerType, rows, targetEntryId, targetDate);
    }

    static PartnerBalanceSnapshot calculateSnapshot(String partnerType,
                                                       List<PartnerStatementRow> rows,
                                                       String targetEntryId,
                                                       String targetDate) {
        if (rows == null || targetEntryId == null || targetEntryId.trim().isEmpty()
                || targetDate == null || targetDate.trim().isEmpty()) {
            throw new IllegalArgumentException("حركات الحساب ومرجع وتاريخ القيد مطلوبة");
        }
        Map<String, Long> balances = new LinkedHashMap<>();
        Map<String, Long> previous = null;
        Map<String, Long> current = null;
        boolean found = false;
        int index = 0;
        while (index < rows.size()) {
            String groupEntryId = rows.get(index).entryId;
            String groupDate = rows.get(index).date;
            if (groupEntryId == null || groupDate == null) {
                throw new IllegalStateException("حركة دفتر الأستاذ لا تحتوي مرجعاً أو تاريخاً");
            }
            int end = index + 1;
            while (end < rows.size() && groupEntryId.equals(rows.get(end).entryId)) end++;
            int chronologicalOrder = groupDate.compareTo(targetDate);
            if (chronologicalOrder > 0
                    || (chronologicalOrder == 0 && groupEntryId.compareTo(targetEntryId) > 0)) {
                previous = new LinkedHashMap<>(balances);
                current = new LinkedHashMap<>(balances);
                found = true;
                break;
            }
            boolean target = targetEntryId.equals(groupEntryId);
            if (target) previous = new LinkedHashMap<>(balances);
            for (int i = index; i < end; i++) {
                PartnerStatementRow row = rows.get(i);
                if (!MoneyCurrency.YER.equals(row.currencyCode)
                        && !MoneyCurrency.SAR.equals(row.currencyCode)) {
                    throw new IllegalStateException("عملة غير مدعومة في كشف حساب الطرف");
                }
                long before = balances.containsKey(row.currencyCode)
                        ? balances.get(row.currencyCode) : 0L;
                long movement = balanceMovement(partnerType, row.debit, row.credit);
                balances.put(row.currencyCode, FinancialMath.add(before, movement));
            }
            if (target) {
                current = new LinkedHashMap<>(balances);
                found = true;
                break;
            }
            index = end;
        }
        if (!found) {
            previous = new LinkedHashMap<>(balances);
            current = new LinkedHashMap<>(balances);
        }
        ensureCurrencies(previous);
        ensureCurrencies(current);
        return new PartnerBalanceSnapshot(previous, current);
    }

    private static void ensureCurrencies(Map<String, Long> balances) {
        if (!balances.containsKey(MoneyCurrency.YER)) balances.put(MoneyCurrency.YER, 0L);
        if (!balances.containsKey(MoneyCurrency.SAR)) balances.put(MoneyCurrency.SAR, 0L);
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
