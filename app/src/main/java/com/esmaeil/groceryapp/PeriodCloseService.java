package com.esmaeil.groceryapp;

import java.util.Locale;
import java.util.UUID;

/**
 * Safe manual month closing. A closed month is immutable to subsequent journal postings.
 * Uses app_settings so existing Room schema and all migrations remain unchanged.
 */
public final class PeriodCloseService {
    private static final String PREFIX = "accounting_period_closed:";
    private final AppDatabase database;

    public PeriodCloseService(AppDatabase database) {
        this.database = database;
    }

    public void closeMonth(String yearMonth) {
        AppUser actor = SessionManager.require(
                database, SessionManager.Permission.MANAGE_ACCOUNTING);
        String period = normalizePeriod(yearMonth);
        String currentMonth = AppDateTime.formatUtc(System.currentTimeMillis()).substring(0, 7);
        if (period.compareTo(currentMonth) >= 0) {
            throw new IllegalArgumentException("لا يمكن إقفال الشهر الحالي أو شهر مستقبلي");
        }
        database.runInTransaction(() -> {
            if (database.erpDao().getSetting(PREFIX + period) != null) {
                return;
            }
            int pendingDrafts = database.erpDao().countPendingSaleDrafts();
            if (pendingDrafts > 0) {
                throw new IllegalStateException("تعذر الإقفال: توجد " + pendingDrafts
                        + " فاتورة بيع معلقة؛ أكملها أو احفظها ثم أغلق المسودة من شاشة الفواتير المعلقة");
            }
            int unposted = database.accountDao().countUnpostedJournalEntries();
            if (unposted > 0) {
                throw new IllegalStateException("تعذر الإقفال: توجد " + unposted
                        + " قيود غير مرحلة؛ راجع مصدر كل قيد قبل إعادة المحاولة");
            }
            int unbalanced = database.accountDao().countUnbalancedPostedJournalEntries();
            if (unbalanced > 0) {
                throw new IllegalStateException("تعذر الإقفال: توجد " + unbalanced
                        + " قيود مرحلة غير متوازنة؛ صحح القيود من شاشة المراجعة");
            }
            long now = System.currentTimeMillis();
            database.erpDao().putSetting(PREFIX + period,
                    actor.userId + "|" + now + "|" + UUID.randomUUID());
            AccountingAccounts.audit(database, actor.userId, "CLOSE",
                    "ACCOUNTING_PERIOD", period,
                    "إقفال الشهر بعد التحقق من المسودات والقيود", now);
        });
    }

    public boolean isMonthClosed(String yearMonth) {
        return database.erpDao().getSetting(PREFIX + normalizePeriod(yearMonth)) != null;
    }

    static void assertPostingAllowed(AppDatabase database, String entryDate) {
        if (entryDate == null || entryDate.length() < 7) {
            throw new IllegalStateException("تاريخ القيد غير صالح");
        }
        String period = normalizePeriod(entryDate.substring(0, 7));
        if (database.erpDao().getSetting(PREFIX + period) != null) {
            throw new IllegalStateException("الفترة المحاسبية " + period
                    + " مقفلة؛ لا يمكن ترحيل قيد جديد إليها");
        }
    }

    private static String normalizePeriod(String value) {
        if (value == null || !value.matches("\\d{4}-(0[1-9]|1[0-2])")) {
            throw new IllegalArgumentException("صيغة الشهر يجب أن تكون YYYY-MM");
        }
        return value.toLowerCase(Locale.ROOT);
    }
}
