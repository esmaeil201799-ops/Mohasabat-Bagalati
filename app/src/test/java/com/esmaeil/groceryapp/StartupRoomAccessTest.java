package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.os.Looper;
import android.widget.Button;

import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.RobolectricTestRunner;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class StartupRoomAccessTest {
    private Context context;

    @Before public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        context.deleteDatabase(AppDatabase.DATABASE_NAME);
        SessionManager.clear();
    }

    @After public void tearDown() {
        SessionManager.clear();
        context.deleteDatabase(AppDatabase.DATABASE_NAME);
    }

    @Test public void loginScreenLoadsInitialOwnerSetupAsynchronously() throws Exception {
        ActivityController<LoginActivity> controller =
                Robolectric.buildActivity(LoginActivity.class).setup();
        try {
            LoginActivity activity = controller.get();
            Button login = activity.findViewById(R.id.btnLogin);
            awaitUiCondition(login::isEnabled);
            assertEquals("تهيئة حساب المالك", login.getText().toString());
            assertEquals(android.view.View.VISIBLE,
                    activity.findViewById(R.id.etPinConfirm).getVisibility());
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test public void mainScreenLoadsOwnerPermissionsAsynchronously() throws Exception {
        createUser("startup-owner", AppUser.ROLE_OWNER);
        SessionManager.establish("startup-owner");
        ActivityController<MainActivity> controller =
                Robolectric.buildActivity(MainActivity.class).setup();
        try {
            Button close = controller.get().findViewById(R.id.btnCloseAccountingPeriod);
            awaitUiCondition(close::isEnabled);
            assertEquals(android.view.View.VISIBLE, close.getVisibility());
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test public void mainScreenHidesAccountingActionsForCashier() throws Exception {
        createUser("startup-cashier", AppUser.ROLE_CASHIER);
        SessionManager.establish("startup-cashier");
        ActivityController<MainActivity> controller =
                Robolectric.buildActivity(MainActivity.class).setup();
        try {
            Button close = controller.get().findViewById(R.id.btnCloseAccountingPeriod);
            awaitUiCondition(() -> close.getVisibility() == android.view.View.GONE);
            assertEquals(android.view.View.GONE, close.getVisibility());
        } finally {
            controller.pause().stop().destroy();
        }
    }

    private void createUser(String id, String role) throws Exception {
        AppDatabase setupDatabase = AppDatabase.open(context);
        runOnWorker(() -> {
            AppUser user = new AppUser();
            user.userId = id;
            user.username = id;
            user.role = role;
            user.createdAt = 1L;
            setupDatabase.erpDao().insertAppUser(user);
        });
        setupDatabase.close();
    }

    private static void awaitUiCondition(Check condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!condition.isTrue() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(10L);
        }
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue("Timed out waiting for asynchronous Room/UI initialization", condition.isTrue());
    }

    private static void runOnWorker(Runnable action) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try { action.run(); }
            catch (Throwable throwable) { failure.set(throwable); }
            finally { done.countDown(); }
        }, "startup-room-test");
        worker.start();
        assertTrue("Room worker did not finish", done.await(8, TimeUnit.SECONDS));
        if (failure.get() != null) throw new AssertionError("Room worker failed", failure.get());
    }

    private interface Check { boolean isTrue(); }
}
