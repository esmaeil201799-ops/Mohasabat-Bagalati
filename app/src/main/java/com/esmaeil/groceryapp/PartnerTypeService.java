package com.esmaeil.groceryapp;

/** Changes a partner classification only when doing so cannot reclassify an open balance. */
public final class PartnerTypeService {
    private final AppDatabase database;

    public PartnerTypeService(AppDatabase database) {
        this.database = database;
    }

    public void changeType(String partnerId, String newType, String reason) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_PARTNERS);
        if (partnerId == null || partnerId.trim().isEmpty()) {
            throw new IllegalArgumentException("الطرف مطلوب");
        }
        if (!BusinessPartner.TYPE_CUSTOMER.equals(newType)
                && !BusinessPartner.TYPE_SUPPLIER.equals(newType)) {
            throw new IllegalArgumentException("صفة الطرف يجب أن تكون عميل أو مورد");
        }
        String normalizedReason = reason == null ? "" : reason.trim();
        if (normalizedReason.isEmpty()) {
            throw new IllegalArgumentException("سبب تغيير الصفة مطلوب");
        }
        database.runInTransaction(() -> {
            BusinessPartner partner = database.erpDao().getPartner(partnerId);
            if (partner == null || !partner.isActive) {
                throw new IllegalArgumentException("الطرف غير موجود أو غير نشط");
            }
            if (newType.equals(partner.type)) {
                throw new IllegalArgumentException("الطرف يحمل هذه الصفة بالفعل");
            }
            if (database.erpDao().countOpenPostedPartnerInvoices(partnerId) > 0) {
                throw new IllegalStateException("لا يمكن تغيير الصفة مع وجود فواتير مرحلة غير مسددة");
            }
            if (!database.erpDao().getPartnerCurrenciesWithNonZeroPostedBalance(partnerId).isEmpty()) {
                throw new IllegalStateException("لا يمكن تغيير الصفة مع وجود رصيد مرحّل؛ سوِّ الرصيد أولاً لكل عملة");
            }
            String oldType = partner.type;
            partner.type = newType;
            if (database.erpDao().updatePartner(partner) != 1) {
                throw new IllegalStateException("تعذر تحديث صفة الطرف");
            }
            AccountingAccounts.audit(database, actor.userId, "RECLASSIFY",
                    "BUSINESS_PARTNER", partnerId,
                    "تغيير صفة الطرف من " + oldType + " إلى " + newType + ". السبب: " + normalizedReason,
                    System.currentTimeMillis());
        });
    }
}
