package com.esmaeil.groceryapp;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class AccountingWebViewBridgeTest {
    @Test
    public void javascriptBridgeDoesNotExposeFinancialAccountOrReportQueries() {
        for (Method method : AccountingWebViewBridge.class.getMethods()) {
            if (!method.isAnnotationPresent(android.webkit.JavascriptInterface.class)) continue;
            String name = method.getName().toLowerCase(java.util.Locale.ROOT);
            assertFalse(name.contains("accountbalance"));
            assertFalse(name.contains("financialstatement"));
            assertFalse(name.contains("accountledger"));
            assertFalse(name.contains("partnerbalance"));
            assertFalse(name.contains("journal"));
        }
    }

    @Test
    public void arithmeticOverflowReturnsArabicFailureEnvelopeWithoutBreakingBridge() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            AccountingWebViewBridge bridge = new AccountingWebViewBridge(null, executor);
            Class<?> operationType = null;
            for (Class<?> nested : AccountingWebViewBridge.class.getDeclaredClasses()) {
                if ("BridgeOperation".equals(nested.getSimpleName())) {
                    operationType = nested;
                    break;
                }
            }
            if (operationType == null) throw new AssertionError("BridgeOperation not found");
            Object overflowingOperation = Proxy.newProxyInstance(
                    operationType.getClassLoader(),
                    new Class<?>[]{operationType},
                    (proxy, method, args) -> {
                        if ("execute".equals(method.getName())) {
                            throw new ArithmeticException("overflow");
                        }
                        return null;
                    });
            Method run = AccountingWebViewBridge.class.getDeclaredMethod("run", operationType);
            run.setAccessible(true);
            String envelope = (String) run.invoke(bridge, overflowingOperation);
            JSONObject response = new JSONObject(envelope);
            assertFalse(response.getBoolean("ok"));
            assertEquals("ARITHMETIC_OVERFLOW", response.getString("errorCode"));
            assertEquals("تعذر إكمال العملية لأن المبلغ تجاوز الحد الحسابي الآمن؛ لم تُعتمد العملية",
                    response.getString("message"));
            assertEquals(JSONObject.NULL, response.get("data"));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void shiftConflictsAndInsufficientRefundCashHaveDistinctArabicCodes() {
        assertEquals("SHIFT_CONFLICT", AccountingWebViewBridge.shiftFailureCode(
                new IllegalStateException("الوردية مغلقة مسبقاً ولا يمكن إغلاقها مرة أخرى")));
        assertEquals("SHIFT_CONFLICT", AccountingWebViewBridge.shiftFailureCode(
                new IllegalStateException("تغيرت حالة الوردية بالتزامن؛ أعد القراءة")));
        assertEquals("CASH_REFUND_INSUFFICIENT", AccountingWebViewBridge.shiftFailureCode(
                new IllegalStateException("رصيد الصندوق غير كافٍ للرد النقدي")));
    }

    @Test
    public void reverseReturnRejectsBlankInputsWithStandardEnvelope() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            AccountingWebViewBridge bridge = new AccountingWebViewBridge(null, executor);
            JSONObject response = new JSONObject(bridge.reverseReturn(" ", "سبب", "key"));
            assertFalse(response.getBoolean("ok"));
            assertEquals("INVALID_INPUT", response.getString("errorCode"));
            assertEquals("معرف المرتجع مطلوب", response.getString("message"));
            assertEquals(JSONObject.NULL, response.get("data"));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void openShiftRejectsNumericStringsAndNonUuidIdempotencyKeys() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            AccountingWebViewBridge bridge = new AccountingWebViewBridge(null, executor);

            JSONObject numericStringPayload = new JSONObject();
            numericStringPayload.put("cashBoxId", "cash-1");
            numericStringPayload.put("openingCash", "100");
            numericStringPayload.put("idempotencyKey", "123e4567-e89b-12d3-a456-426614174000");
            JSONObject numericString = new JSONObject(bridge.openShift(numericStringPayload.toString()));
            assertFalse(numericString.getBoolean("ok"));
            assertEquals("INVALID_INPUT", numericString.getString("errorCode"));

            JSONObject invalidKeyPayload = new JSONObject();
            invalidKeyPayload.put("cashBoxId", "cash-1");
            invalidKeyPayload.put("openingCash", 100);
            invalidKeyPayload.put("idempotencyKey", "not-a-uuid");
            JSONObject invalidKey = new JSONObject(bridge.openShift(invalidKeyPayload.toString()));
            assertFalse(invalidKey.getBoolean("ok"));
            assertEquals("INVALID_INPUT", invalidKey.getString("errorCode"));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void shiftOperationsExposeNonBlockingCallbackEntryPoints() throws Exception {
        assertEquals(void.class, AccountingWebViewBridge.class
                .getMethod("reverseReturnAsync", String.class, String.class,
                        String.class, String.class).getReturnType());
        assertEquals(void.class, AccountingWebViewBridge.class
                .getMethod("calcWorkShiftMetricsAsync", String.class, String.class).getReturnType());
        assertEquals(void.class, AccountingWebViewBridge.class
                .getMethod("openShiftAsync", String.class, String.class).getReturnType());
        assertEquals(void.class, AccountingWebViewBridge.class
                .getMethod("checkCashRefundAvailableAsync", String.class, String.class).getReturnType());
        assertEquals(void.class, AccountingWebViewBridge.class
                .getMethod("closeShiftAsync", String.class, String.class).getReturnType());
        assertEquals(void.class, AccountingWebViewBridge.class
                .getMethod("getShiftSummaryAsync", String.class, String.class).getReturnType());
    }

    @Test
    public void cashBoxAndLegacyExportPermissionBridgeMethodsAreExposedAsynchronously() throws Exception {
        assertEquals(void.class, AccountingWebViewBridge.class
                .getMethod("getActiveCashBoxAsync", String.class, String.class).getReturnType());
        assertEquals(void.class, AccountingWebViewBridge.class
                .getMethod("getLegacyExportPermissionAsync", String.class).getReturnType());
    }

    @Test
    public void workShiftMetricsRejectsMalformedJsonBeforeDatabaseAccess() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            AccountingWebViewBridge bridge = new AccountingWebViewBridge(null, executor);
            JSONObject response = new JSONObject(bridge.calcWorkShiftMetrics("{"));
            assertFalse(response.getBoolean("ok"));
            assertEquals("INVALID_INPUT", response.getString("errorCode"));
            assertEquals("صيغة بيانات الوردية غير صحيحة", response.getString("message"));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void workShiftMetricsRejectsMissingRequiredFieldsBeforeDatabaseAccess()
            throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            AccountingWebViewBridge bridge = new AccountingWebViewBridge(null, executor);
            JSONObject response = new JSONObject(bridge.calcWorkShiftMetrics("{}"));
            assertFalse(response.getBoolean("ok"));
            assertEquals("INVALID_INPUT", response.getString("errorCode"));
            assertEquals("الحقل مطلوب: openingCash", response.getString("message"));
        } finally {
            executor.shutdownNow();
        }
    }
}
