package com.esmaeil.groceryapp;

import org.json.JSONObject;
import org.junit.Test;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class AccountingWebViewBridgeTest {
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
