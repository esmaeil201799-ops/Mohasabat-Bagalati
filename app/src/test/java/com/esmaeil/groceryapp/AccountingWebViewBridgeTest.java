package com.esmaeil.groceryapp;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class AccountingWebViewBridgeTest {
    @Test
    public void arithmeticOverflowReturnsArabicFailureEnvelopeWithoutBreakingBridge() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            AccountingWebViewBridge bridge = new AccountingWebViewBridge(null, executor);
            JSONObject payload = new JSONObject();
            payload.put("openingCash", Long.MAX_VALUE);
            payload.put("receipts", 1);
            payload.put("payments", 0);
            payload.put("cashRefunds", 0);
            payload.put("actualCash", 0);
            JSONObject response = new JSONObject(bridge.calcWorkShiftMetrics(payload.toString()));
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
            JSONObject numericString = new JSONObject(bridge.openShift(
                    "{\"cashBoxId\":\"cash-1\",\"openingCash\":\"100\","
                            + "\"idempotencyKey\":\"123e4567-e89b-12d3-a456-426614174000\"}"));
            assertFalse(numericString.getBoolean("ok"));
            assertEquals("INVALID_INPUT", numericString.getString("errorCode"));

            JSONObject invalidKey = new JSONObject(bridge.openShift(
                    "{\"cashBoxId\":\"cash-1\",\"openingCash\":100,"
                            + "\"idempotencyKey\":\"not-a-uuid\"}"));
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
