package com.esmaeil.groceryapp;

import java.util.List;

/** Reversible partner archival; posted history is never deleted. */
public final class PartnerArchiveService {
    private final AppDatabase database;

    public PartnerArchiveService(AppDatabase database) {
        this.database = database;
    }

    public void archivePartner(String partnerId, String reason) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_PARTNERS);
        String note = requireReason(reason);
        database.runInTransaction(() -> {
            BusinessPartner partner = database.erpDao().getPartner(partnerId);
            if (partner == null || !partner.isActive) {
                throw new IllegalArgumentException("العميل أو المورد غير موجود أو موقوف بالفعل");
            }
            if (database.erpDao().countOpenPostedPartnerInvoices(partnerId) > 0) {
                throw new IllegalStateException("لا يمكن إيقاف الطرف مع وجود فواتير مرحلة غير مسددة");
            }
            List<String> currencies = database.erpDao()
                    .getPartnerCurrenciesWithNonZeroPostedBalance(partnerId);
            if (!currencies.isEmpty()) {
                throw new IllegalStateException("لا يمكن إيقاف الطرف مع وجود رصيد مرحّل: "
                        + String.join("، ", currencies));
            }
            if (database.erpDao().softDeletePartner(partnerId) != 1) {
                throw new IllegalStateException("تعذر إيقاف الطرف");
            }
            AccountingAccounts.audit(database, actor.userId, "ARCHIVE",
                    "BUSINESS_PARTNER", partnerId, note, System.currentTimeMillis());
        });
    }

    public void restorePartner(String partnerId, String reason) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_PARTNERS);
        String note = requireReason(reason);
        database.runInTransaction(() -> {
            BusinessPartner partner = database.erpDao().getPartner(partnerId);
            if (partner == null || partner.isActive) {
                throw new IllegalArgumentException("العميل أو المورد غير موجود في قائمة الموقوفين");
            }
            partner.isActive = true;
            if (database.erpDao().updatePartner(partner) != 1) {
                throw new IllegalStateException("تعذرت استعادة العميل أو المورد");
            }
            AccountingAccounts.audit(database, actor.userId, "RESTORE",
                    "BUSINESS_PARTNER", partnerId, note, System.currentTimeMillis());
        });
    }

    private static String requireReason(String reason) {
        String value = reason == null ? "" : reason.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("سبب الإيقاف أو الاستعادة مطلوب");
        }
        return value;
    }
}
