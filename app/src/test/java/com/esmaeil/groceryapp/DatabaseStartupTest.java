package com.esmaeil.groceryapp;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class DatabaseStartupTest {
    @Test
    public void refusesToOpenRoomOnMainThread() {
        Context context = ApplicationProvider.getApplicationContext();
        try {
            DatabaseStartup.open(context, "startup-main-thread-test.db");
            fail("Database startup must not run on the UI thread");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("خيط الواجهة"));
        }
    }

    @Test
    public void opensAndValidatesRoomOnWorkerThread() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        String databaseName = "startup-worker-test-" + System.nanoTime() + ".db";
        ExecutorService executor = Executors.newSingleThreadExecutor();
        AppDatabase database = null;
        try {
            Future<AppDatabase> opened = executor.submit(
                    () -> DatabaseStartup.open(context, databaseName));
            database = opened.get(30, TimeUnit.SECONDS);
            assertNotNull(database.getOpenHelper().getWritableDatabase());
        } finally {
            if (database != null) database.close();
            executor.shutdownNow();
            context.deleteDatabase(databaseName);
        }
    }
}
