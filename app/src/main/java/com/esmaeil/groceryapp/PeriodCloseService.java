package com.esmaeil.groceryapp;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;

public final class PeriodCloseService {
    private static final String MONTH_PREFIX = "accounting_period_closed:";
    private static final String DAY_PREFIX = "accounting_day_closed:";
    private final AppDatabase database;

    public PeriodCloseService(AppDatabase database) { this.database = database; }

    public void closeMonth(String yearMonth) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_ACCOUNTING);
        String period = normalizeMonth(yearMonth);
        if (period.compareTo(formatLocal(new Date(), "yyyy-MM")) >= 0) {
            throw new IllegalArgumentException("لا يمكن إقفال الشهر الحالي أو شهر مستقبلي");
        }
        closePeriod(MONTH_PREFIX, period, "ACCOUNTING_PERIOD", actor.userId);
    }

    public void closeDay(String date) {
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_ACCOUNTING);
        String day = normalizeDay(date);
        if (day.compareTo(formatLocal(new Date(), "yyyy-MM-dd")) >= 0) {
            throw new IllegalArgumentException("لا يمكن إقفال اليوم الحالي أو يوم مستقبلي");
        }
        closePeriod(DAY_PREFIX, day, "ACCOUNTING_DAY", actor.userId);
    }

    void closeScheduledPeriod(String mode) {
        Calendar calendar = Calendar.getInstance();
        String period;
        String prefix;
        String entityType;
        if ("DAILY".equals(mode)) {
            calendar.add(Calendar.DAY_OF_MONTH, -1);
            period = formatLocal(calendar.getTime(), "yyyy-MM-dd");
            prefix = DAY_PREFIX;
            entityType = "ACCOUNTING_DAY";
        } else if ("MONTHLY".equals(mode)) {
            calendar.add(Calendar.MONTH, -1);
            calendar.set(Calendar.DAY_OF_MONTH, 1);
            period = formatLocal(calendar.getTime(), "yyyy-MM");
            prefix = MONTH_PREFIX;
            entityType = "ACCOUNTING_PERIOD";
        } else {
            throw new IllegalArgumentException("جدول الإقفال التلقائي غير صالح");
        }
        closePeriod(prefix, period, entityType, "SYSTEM:SCHEDULER");
    }

    private void closePeriod(String prefix, String period, String entityType, String actorId) {
        database.runInTransaction(() -> {
            if (database.erpDao().getSetting(prefix + period) != null) return;
            int outstandingCreditSales = database.erpDao().countOutstandingPostedCreditSales();
            if (outstandingCreditSales > 0) throw new IllegalStateException("تعذر الإقفال: توجد "
                    + outstandingCreditSales + " فاتورة بيع آجلة مرحلة غير مسددة؛ حصّل الرصيد أو عالج المرتجع المرتبط أولاً");
            int drafts = database.erpDao().countPendingSaleDrafts();
            if (drafts > 0) throw new IllegalStateException("تعذر الإقفال: توجد " + drafts
                    + " فاتورة بيع معلقة؛ أكملها أو أغلق المسودة أولاً");
            int unposted = database.accountDao().countUnpostedJournalEntries();
            if (unposted > 0) throw new IllegalStateException("تعذر الإقفال: توجد "
                    + unposted + " قيود غير مرحلة؛ راجع مصدر كل قيد");
            int unbalanced = database.accountDao().countUnbalancedPostedJournalEntries();
            if (unbalanced > 0) throw new IllegalStateException("تعذر الإقفال: توجد "
                    + unbalanced + " قيود مرحلة غير متوازنة؛ صحح القيود أولاً");
            long now = System.currentTimeMillis();
            database.erpDao().putSetting(prefix + period,
                    actorId + "|" + now + "|" + UUID.randomUUID());
            AccountingAccounts.audit(database, actorId, "CLOSE", entityType, period,
                    "إقفال الفترة بعد التحقق من المسودات والقيود", now);
        });
    }

    public boolean isMonthClosed(String month) {
        return database.erpDao().getSetting(MONTH_PREFIX + normalizeMonth(month)) != null;
    }

    public boolean isDayClosed(String day) {
        return database.erpDao().getSetting(DAY_PREFIX + normalizeDay(day)) != null;
    }

    static void assertPostingAllowed(AppDatabase database, String entryDate) {
        String localDate = localDateFromEntry(entryDate);
        if (database.erpDao().getSetting(DAY_PREFIX + localDate) != null) {
            throw new IllegalStateException("اليوم المحاسبي " + localDate + " مقفل");
        }
        String month = localDate.substring(0, 7);
        if (database.erpDao().getSetting(MONTH_PREFIX + month) != null) {
            throw new IllegalStateException("الفترة المحاسبية " + month + " مقفلة");
        }
    }

    private static String localDateFromEntry(String value) {
        if (value == null || value.trim().isEmpty()) throw new IllegalStateException("تاريخ القيد غير صالح");
        if (value.length() == 10) {
            return normalizeDay(value);
        }
        String[] patterns = {
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                "yyyy-MM-dd'T'HH:mm:ss'Z'"
        };
        for (String pattern : patterns) {
            SimpleDateFormat utc = new SimpleDateFormat(pattern, Locale.ROOT);
            utc.setLenient(false);
            utc.setTimeZone(TimeZone.getTimeZone("UTC"));
            try {
                Date parsed = utc.parse(value);
                if (parsed != null) return formatLocal(parsed, "yyyy-MM-dd");
            } catch (ParseException ignored) {
                // Try the other ISO-8601 precision used by legacy and test entries.
            }
        }
        throw new IllegalStateException("تعذر قراءة تاريخ القيد");
    }

    private static String formatLocal(Date date, String pattern) {
        return new SimpleDateFormat(pattern, Locale.ROOT).format(date);
    }

    private static String normalizeMonth(String value) {
        if (value == null || !value.matches("\\d{4}-(0[1-9]|1[0-2])")) {
            throw new IllegalArgumentException("صيغة الشهر يجب أن تكون YYYY-MM");
        }
        return value;
    }

    private static String normalizeDay(String value) {
        if (value == null || !value.matches("\\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])")) {
            throw new IllegalArgumentException("صيغة اليوم يجب أن تكون YYYY-MM-DD");
        }
        try {
            SimpleDateFormat parser = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
            parser.setLenient(false);
            if (parser.parse(value) == null) throw new IllegalArgumentException("تاريخ اليوم غير صالح");
        } catch (ParseException error) {
            throw new IllegalArgumentException("تاريخ اليوم غير صالح", error);
        }
        return value;
    }
}
