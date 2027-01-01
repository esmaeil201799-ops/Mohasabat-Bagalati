package com.esmaeil.groceryapp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Optional per-currency customer credit ceilings stored without changing Room v14. */
public final class CustomerCreditLimitService {
    private static final String KEY_PREFIX = "customer_credit_limit:";
    private final AppDatabase database;

    public CustomerCreditLimitService(AppDatabase database) {
        if (database == null) throw new IllegalArgumentException("قاعدة البيانات مطلوبة");
        this.database = database;
    }

    public void setLimit(String partnerId, String currencyCode, long limit) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_PARTNERS);
        MoneyCurrency.requireSupported(currencyCode);
        if (partnerId == null || partnerId.trim().isEmpty() || limit < 0) {
            throw new IllegalArgumentException("العميل وحد الائتمان غير صالحين");
        }
        BusinessPartner partner = database.erpDao().getPartner(partnerId);
        if (partner == null || !partner.isActive
                || !BusinessPartner.TYPE_CUSTOMER.equals(partner.type)) {
            throw new IllegalArgumentException("اختر عميلاً نشطاً");
        }
        database.runInTransaction(() -> {
            database.erpDao().putSetting(key(partnerId, currencyCode), Long.toString(limit));
            insertAudit(actor, partnerId, currencyCode, Long.toString(limit));
        });
    }

    public void clearLimit(String partnerId, String currencyCode) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_PARTNERS);
        MoneyCurrency.requireSupported(currencyCode);
        BusinessPartner partner = database.erpDao().getPartner(partnerId);
        if (partner == null || !BusinessPartner.TYPE_CUSTOMER.equals(partner.type)) {
            throw new IllegalArgumentException("العميل غير موجود");
        }
        database.runInTransaction(() -> {
            database.erpDao().deleteSetting(key(partnerId, currencyCode));
            insertAudit(actor, partnerId, currencyCode, "UNLIMITED");
        });
    }

    private void insertAudit(AppUser actor, String partnerId, String currencyCode, String value) {
        AuditEvent event = new AuditEvent();
        event.eventId = java.util.UUID.randomUUID().toString();
        event.userId = actor.userId;
        event.action = "UPDATE_CUSTOMER_CREDIT_LIMIT";
        event.entityType = "BUSINESS_PARTNER";
        event.entityId = partnerId;
        event.details = "currency=" + currencyCode + ";limit=" + value;
        event.createdAt = System.currentTimeMillis();
        database.erpDao().insertAuditEvent(event);
    }

    public Long getLimit(String partnerId, String currencyCode) {
        MoneyCurrency.requireSupported(currencyCode);
        String value = database.erpDao().getSetting(key(partnerId, currencyCode));
        if (value == null) return null; // No configured limit means unlimited, preserving legacy behavior.
        try {
            long parsed = Long.parseLong(value);
            if (parsed < 0) throw new NumberFormatException("negative");
            return parsed;
        } catch (NumberFormatException invalid) {
            throw new IllegalStateException("إعداد حد ائتمان العميل تالف؛ أوقف البيع الآجل حتى تصحيحه");
        }
    }

    /** Called inside SaleService's posting transaction after the customer is resolved. */
    public void assertCanExtendCredit(String partnerId, String currencyCode, long newDue) {
        if (newDue <= 0) return;
        Long limit = getLimit(partnerId, currencyCode);
        if (limit == null) return;
        long existingExposure = 0;
        BusinessPartner partner = database.erpDao().getPartner(partnerId);
        if (partner == null || !BusinessPartner.TYPE_CUSTOMER.equals(partner.type)) {
            throw new IllegalArgumentException("العميل غير موجود");
        }
        List<PartnerStatementRow> movements =
                database.erpDao().getPartnerStatementRows(partnerId);
        Map<String, Long> balances = new LinkedHashMap<>();
        for (PartnerStatementRow row : movements) {
            if (!currencyCode.equals(row.currencyCode)) continue;
            long current = balances.containsKey(currencyCode) ? balances.get(currencyCode) : 0L;
            balances.put(currencyCode, FinancialMath.add(current,
                    PartnerBalanceService.balanceMovement(partner.type, row.debit, row.credit)));
        }
        existingExposure = Math.max(0L,
                balances.containsKey(currencyCode) ? balances.get(currencyCode) : 0L);
        try {
            proposedExposure(existingExposure, newDue, limit);
        } catch (IllegalStateException exceeded) {
            throw new IllegalStateException("تجاوز حد ائتمان العميل: المستحق الحالي "
                    + existingExposure + "، المطلوب إضافته " + newDue
                    + "، الحد المسموح " + limit + " " + currencyCode, exceeded);
        }
    }

    static String key(String partnerId, String currencyCode) {
        return KEY_PREFIX + partnerId + ":" + currencyCode;
    }

    static long proposedExposure(long currentExposure, long newDue, long limit) {
        if (currentExposure < 0 || newDue < 0 || limit < 0) {
            throw new IllegalArgumentException("قيم حد الائتمان غير صالحة");
        }
        long proposed = FinancialMath.add(currentExposure, newDue);
        if (proposed > limit) {
            throw new IllegalStateException("تجاوز حد ائتمان العميل");
        }
        return proposed;
    }
}
