package com.esmaeil.groceryapp;

import android.content.Context;

import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

import java.util.Calendar;
import java.util.concurrent.TimeUnit;

public final class AccountingPeriodScheduler {
    static final String SETTING_KEY = "accounting_period_schedule";
    static final String LAST_RESULT_KEY = "accounting_period_last_result";
    static final String UNIQUE_WORK = "mohasabat-accounting-period-close";

    private AccountingPeriodScheduler() {}

    public static void configure(AppDatabase database, Context context, String mode, String time) {
        if ("OFF".equals(mode)) {
            database.runInTransaction(() -> database.erpDao().deleteSetting(SETTING_KEY));
            WorkManager.getInstance(context.getApplicationContext()).cancelUniqueWork(UNIQUE_WORK);
            return;
        }
        if (!"DAILY".equals(mode) && !"MONTHLY".equals(mode)) {
            throw new IllegalArgumentException("اختر الإقفال اليومي أو الشهري");
        }
        if (time == null || !time.matches("([01]\\d|2[0-3]):[0-5]\\d")) {
            throw new IllegalArgumentException("أدخل الوقت بصيغة HH:mm");
        }
        database.runInTransaction(() -> database.erpDao().putSetting(SETTING_KEY, mode + "|" + time));
        scheduleNext(database, context);
    }

    public static void scheduleNext(AppDatabase database, Context context) {
        String value = database.erpDao().getSetting(SETTING_KEY);
        WorkManager manager = WorkManager.getInstance(context.getApplicationContext());
        if (value == null || value.trim().isEmpty()) {
            manager.cancelUniqueWork(UNIQUE_WORK);
            return;
        }
        String[] parts = value.split("\\|", -1);
        if (parts.length != 2 || (!"DAILY".equals(parts[0]) && !"MONTHLY".equals(parts[0]))
                || !parts[1].matches("([01]\\d|2[0-3]):[0-5]\\d")) {
            database.erpDao().putSetting(LAST_RESULT_KEY,
                    "BLOCKED|" + System.currentTimeMillis() + "|إعداد الجدولة غير صالح");
            manager.cancelUniqueWork(UNIQUE_WORK);
            return;
        }
        String[] time = parts[1].split(":");
        int hour = Integer.parseInt(time[0]);
        int minute = Integer.parseInt(time[1]);
        Calendar now = Calendar.getInstance();
        Calendar next = Calendar.getInstance();
        next.set(Calendar.HOUR_OF_DAY, hour);
        next.set(Calendar.MINUTE, minute);
        next.set(Calendar.SECOND, 0);
        next.set(Calendar.MILLISECOND, 0);
        if ("MONTHLY".equals(parts[0])) {
            next.set(Calendar.DAY_OF_MONTH, 1);
            if (!next.after(now)) next.add(Calendar.MONTH, 1);
        } else if (!next.after(now)) {
            next.add(Calendar.DAY_OF_MONTH, 1);
        }
        long delay = Math.max(0L, next.getTimeInMillis() - now.getTimeInMillis());
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(AccountingPeriodWorker.class)
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .addTag(UNIQUE_WORK)
                .build();
        manager.enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.REPLACE, request);
    }

    static void scheduleNextFromWorker(Context context) {
        AppDatabase database = AppDatabase.open(context.getApplicationContext());
        try {
            scheduleNext(database, context);
        } finally {
            database.close();
        }
    }

    static String formatLastResult(String value) {
        if (value == null || value.trim().isEmpty()) return "لم ينفذ إقفال مجدول بعد";
        String[] parts = value.split("\\|", 3);
        if (parts.length < 3) return value;
        return ("SUCCESS".equals(parts[0]) ? "آخر إقفال تلقائي ناجح: "
                : "آخر محاولة إقفال متوقفة: ") + parts[2];
    }
}
