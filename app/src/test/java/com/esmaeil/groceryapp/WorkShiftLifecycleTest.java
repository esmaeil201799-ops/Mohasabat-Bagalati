package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.Description;
import org.junit.runner.RunWith;
import org.junit.rules.TestRule;
import org.junit.runners.model.Statement;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class WorkShiftLifecycleTest {
    private static final String DB_NAME = "workshift-lifecycle-test.db";
    private Context context;
    private AppDatabase database;

    @Rule
    public final TestRule runRoomWorkOffMainThread = new TestRule() {
        @Override
        public Statement apply(Statement base, Description description) {
            return new Statement() {
                @Override
                public void evaluate() throws Throwable {
                    AtomicReference<Throwable> failure = new AtomicReference<>();
                    Thread thread = new Thread(() -> {
                        try {
                            base.evaluate();
                        } catch (Throwable throwable) {
                            failure.set(throwable);
                        }
                    }, "WorkShiftTest-" + description.getMethodName());
                    thread.setContextClassLoader(Thread.currentThread().getContextClassLoader());
                    thread.start();
                    thread.join();
                    if (failure.get() != null) throw failure.get();
                }
            };
        }
    };

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        context.deleteDatabase(DB_NAME);
        database = AppDatabase.open(context, DB_NAME);
        AppUser owner = new AppUser();
        owner.userId = "workshift-owner";
        owner.username = "workshift-owner";
        owner.role = AppUser.ROLE_OWNER;
        owner.isActive = true;
        owner.createdAt = System.currentTimeMillis();
        database.erpDao().insertAppUser(owner);
        SessionManager.establish(owner.userId);
        insertCashBox("cash-yer");
        insertCashBox("cash-empty");
    }

    @After
    public void tearDown() {
        SessionManager.clear();
        if (database != null) database.close();
        if (context != null) context.deleteDatabase(DB_NAME);
    }

    @Test
    public void openingRecordingIdempotencyAndCloseAreAtomic() {
        WorkShiftService service = new WorkShiftService(database);
        WorkShift shift = service.openShift("cash-yer", 500L);
        assertNotNull(shift);
        assertEquals("OPEN", shift.status);
        assertEquals(shift.shiftId,
                WorkShiftService.findOpenShiftId(database, "workshift-owner", "cash-yer"));

        WorkShift retryOpen = service.openShift("cash-yer", 500L);
        assertEquals(shift.shiftId, retryOpen.shiftId);
        assertThrows(IllegalStateException.class, () -> service.openShift("cash-yer", 501L));

        CashMovement movement = service.recordCashMovement(
                shift.shiftId, "SHIFT_TEST", "cash-count-1", 1000L, "shift-cash-idem-1");
        CashMovement retry = service.recordCashMovement(
                shift.shiftId, "SHIFT_TEST", "cash-count-1", 1000L, "shift-cash-idem-1");
        assertEquals(movement.movementId, retry.movementId);
        assertThrows(IllegalStateException.class, () -> service.recordCashMovement(
                shift.shiftId, "SHIFT_TEST", "cash-count-1", 900L, "shift-cash-idem-1"));
        assertEquals(1, database.erpDao().getCashMovementsForShift(shift.shiftId).size());

        WorkShift closed = service.closeShift(shift.shiftId, 1500L);
        assertEquals("CLOSED", closed.status);
        assertEquals(Long.valueOf(1500L), closed.expectedCash);
        assertEquals(Long.valueOf(1500L), closed.actualCash);
        assertNull(WorkShiftService.findOpenShiftId(database, "workshift-owner", "cash-yer"));
        assertThrows(IllegalStateException.class, () -> service.closeShift(shift.shiftId, 1500L));
        assertThrows(IllegalStateException.class, () -> service.assertRefundAvailable("cash-empty", 1L));
    }

    @Test
    public void cashierCannotCloseAnotherUsersShift() {
        WorkShiftService service = new WorkShiftService(database);
        WorkShift shift = service.openShift("cash-yer", 250L);
        AppUser cashier = new AppUser();
        cashier.userId = "workshift-cashier";
        cashier.username = "workshift-cashier";
        cashier.role = AppUser.ROLE_CASHIER;
        cashier.isActive = true;
        cashier.createdAt = System.currentTimeMillis();
        database.erpDao().insertAppUser(cashier);

        SessionManager.establish(cashier.userId);
        assertThrows(SecurityException.class, () -> service.closeShift(shift.shiftId, 250L));
        assertEquals("OPEN", database.erpDao().getWorkShift(shift.shiftId).status);

        SessionManager.establish("workshift-owner");
        String closeKey = "123e4567-e89b-12d3-a456-426614174099";
        String fingerprint = "shiftId=" + shift.shiftId + ";actualCash=250";
        assertEquals("CLOSED", service.closeShift(
                shift.shiftId, 250L, closeKey, fingerprint).status);
        SessionManager.establish(cashier.userId);
        assertThrows(SecurityException.class, () -> service.closeShift(
                shift.shiftId, 250L, closeKey, fingerprint));
    }

    @Test
    public void onlyOneConcurrentCloseCanCommit() throws Exception {
        WorkShiftService service = new WorkShiftService(database);
        WorkShift shift = service.openShift("cash-yer", 0L);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> first = executor.submit(() -> closeAfterGate(service, shift.shiftId, start));
            Future<Boolean> second = executor.submit(() -> closeAfterGate(service, shift.shiftId, start));
            start.countDown();
            int successes = (first.get() ? 1 : 0) + (second.get() ? 1 : 0);
            assertEquals(1, successes);
            assertEquals("CLOSED", database.erpDao().getWorkShift(shift.shiftId).status);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void overflowRollsBackCloseAndLeavesShiftOpen() {
        WorkShiftService service = new WorkShiftService(database);
        WorkShift shift = service.openShift("cash-yer", Long.MAX_VALUE);
        service.recordCashMovement(
                shift.shiftId, "SHIFT_TEST", "overflow", 1L, "shift-overflow-idem");
        assertThrows(ArithmeticException.class, () -> service.closeShift(shift.shiftId, 0L));
        assertEquals("OPEN", database.erpDao().getWorkShift(shift.shiftId).status);
        assertEquals(1, database.erpDao().getCashMovementsForShift(shift.shiftId).size());
    }

    private boolean closeAfterGate(WorkShiftService service, String shiftId,
                                   CountDownLatch start) throws Exception {
        start.await();
        try {
            service.closeShift(shiftId, 0L);
            return true;
        } catch (IllegalStateException expected) {
            return false;
        }
    }

    private void insertCashBox(String id) {
        CashBox cashBox = new CashBox();
        cashBox.cashBoxId = id;
        cashBox.name = id;
        cashBox.currencyCode = MoneyCurrency.YER;
        cashBox.isActive = true;
        cashBox.createdAt = System.currentTimeMillis();
        database.erpDao().insertCashBox(cashBox);
    }
}
