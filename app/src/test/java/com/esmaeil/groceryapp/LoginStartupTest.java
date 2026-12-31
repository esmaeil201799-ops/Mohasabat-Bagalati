package com.esmaeil.groceryapp;

import static org.junit.Assert.assertTrue;

import android.os.Looper;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.RobolectricTestRunner;

import java.lang.reflect.Field;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class LoginStartupTest {
    @Test
    public void loginActivityLoadsLocalDatabaseAndEnablesLoginAfterBackgroundStartup()
            throws Exception {
        ActivityController<LoginActivity> controller =
                Robolectric.buildActivity(LoginActivity.class).setup();
        ExecutorService databaseExecutor = null;
        try {
            LoginActivity activity = controller.get();
            Field executorField = LoginActivity.class.getDeclaredField("databaseExecutor");
            executorField.setAccessible(true);
            databaseExecutor = (ExecutorService) executorField.get(activity);

            // A queued barrier proves the database-open/count task has left the worker queue.
            databaseExecutor.submit(() -> { }).get(30, TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            assertTrue("Login must become available after local Room startup",
                    activity.findViewById(R.id.btnLogin).isEnabled());
        } finally {
            controller.pause();
            controller.stop();
            controller.destroy();
            if (databaseExecutor != null) {
                databaseExecutor.awaitTermination(10, TimeUnit.SECONDS);
            }
        }
    }
}
