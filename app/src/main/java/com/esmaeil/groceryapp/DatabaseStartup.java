package com.esmaeil.groceryapp;

import android.content.Context;
import android.os.Looper;

/** Opens and validates the local Room database on a worker thread before screens use it. */
final class DatabaseStartup {
    private DatabaseStartup() {}

    static AppDatabase open(Context context) {
        return open(context, AppDatabase.DATABASE_NAME);
    }

    static AppDatabase open(Context context, String databaseName) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException(
                    "يجب فتح قاعدة البيانات المحلية خارج خيط الواجهة");
        }
        AppDatabase database = AppDatabase.open(context.getApplicationContext(), databaseName);
        try {
            database.getOpenHelper().getWritableDatabase();
            return database;
        } catch (RuntimeException exception) {
            try {
                database.close();
            } catch (RuntimeException closeError) {
                exception.addSuppressed(closeError);
            }
            throw new IllegalStateException(
                    "تعذر فتح قاعدة البيانات المحلية أو التحقق من سلامتها؛ لم تُحذف البيانات.",
                    exception);
        }
    }
}
