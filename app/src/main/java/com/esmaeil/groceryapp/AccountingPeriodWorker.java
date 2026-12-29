package com.esmaeil.groceryapp;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

public final class AccountingPeriodWorker extends Worker {
    public AccountingPeriodWorker(@NonNull Context context,
                                  @NonNull WorkerParameters parameters) {
        super(context, parameters);
    }

    @NonNull
    @Override
    public Result doWork() {
        AppDatabase database = null;
        try {
            database = AppDatabase.open(getApplicationContext());
            String schedule = database.erpDao().getSetting(AccountingPeriodScheduler.SETTING_KEY);
            if (schedule == null) return Result.success();
            String[] parts = schedule.split("\\|", -1);
            if (parts.length != 2) {
                database.erpDao().putSetting(AccountingPeriodScheduler.LAST_RESULT_KEY,
                        "BLOCKED|" + System.currentTimeMillis() + "|إعداد الجدولة غير صالح");
            } else {
                try {
                    new PeriodCloseService(database).closeScheduledPeriod(parts[0]);
                    String label = "DAILY".equals(parts[0])
                            ? "إقفال اليوم السابق" : "إقفال الشهر السابق";
                    database.erpDao().putSetting(AccountingPeriodScheduler.LAST_RESULT_KEY,
                            "SUCCESS|" + System.currentTimeMillis() + "|" + label);
                } catch (RuntimeException blocked) {
                    String reason = blocked.getMessage() == null ? "تعذر الإقفال" : blocked.getMessage();
                    database.erpDao().putSetting(AccountingPeriodScheduler.LAST_RESULT_KEY,
                            "BLOCKED|" + System.currentTimeMillis() + "|" + reason);
                }
            }
        } catch (RuntimeException failure) {
            return Result.retry();
        } finally {
            if (database != null) database.close();
        }
        AccountingPeriodScheduler.scheduleNextFromWorker(getApplicationContext());
        return Result.success();
    }
}
