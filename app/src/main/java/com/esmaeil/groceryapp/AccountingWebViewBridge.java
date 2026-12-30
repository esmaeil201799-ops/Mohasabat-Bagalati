package com.esmaeil.groceryapp;

import android.webkit.JavascriptInterface;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * Narrow JavaScript boundary for the trusted, bundled accounting page.
 * Database work is always delegated to the supplied background executor.
 */
public final class AccountingWebViewBridge {
    private static final int MAX_PAYLOAD_LENGTH = 4096;
    private final AppDatabase database;
    private final ExecutorService executor;

    AccountingWebViewBridge(AppDatabase database, ExecutorService executor) {
        this.database = database;
        this.executor = executor;
    }

    @JavascriptInterface
    public String reverseReturn(String originalReturnInvoiceId, String reason,
                                String idempotencyKey) {
        return run(() -> {
            requireText(originalReturnInvoiceId, "معرف المرتجع مطلوب", 128);
            requireText(reason, "سبب العكس مطلوب", 500);
            requireText(idempotencyKey, "مفتاح منع التكرار مطلوب", 128);
            Invoice reversed = new ReturnReversalService(database).reverse(
                    originalReturnInvoiceId.trim(), reason.trim(), idempotencyKey.trim());
            JSONObject data = new JSONObject();
            put(data, "invoiceId", reversed.invoiceId);
            put(data, "type", reversed.type);
            put(data, "status", reversed.status);
            put(data, "total", reversed.total);
            put(data, "currencyCode", reversed.currencyCode);
            put(data, "originalInvoiceId", reversed.originalInvoiceId);
            return success(data);
        });
    }

    @JavascriptInterface
    public String calcWorkShiftMetrics(String payloadJson) {
        return run(() -> {
            requireText(payloadJson, "بيانات الوردية مطلوبة", MAX_PAYLOAD_LENGTH);
            JSONObject payload;
            try {
                payload = new JSONObject(payloadJson);
            } catch (JSONException exception) {
                throw new IllegalArgumentException("صيغة بيانات الوردية غير صحيحة");
            }
            long openingCash = requiredNonNegative(payload, "openingCash");
            long receipts = requiredNonNegative(payload, "receipts");
            long payments = requiredNonNegative(payload, "payments");
            long cashRefunds = requiredNonNegative(payload, "cashRefunds");
            long actualCash = requiredNonNegative(payload, "actualCash");

            SessionManager.require(database, SessionManager.Permission.VIEW_FINANCIAL_REPORTS);
            long expected = WorkShiftService.expectedCash(
                    openingCash, receipts, payments, cashRefunds);
            WorkShiftService.Difference difference =
                    WorkShiftService.difference(expected, actualCash);
            JSONObject data = new JSONObject();
            put(data, "expectedCash", expected);
            put(data, "actualCash", actualCash);
            put(data, "differenceAmount", difference.amount);
            put(data, "differenceType", difference.type.name());
            return success(data);
        });
    }

    private String run(BridgeOperation operation) {
        Future<String> future;
        try {
            future = executor.submit(() -> {
                try {
                    return operation.execute();
                } catch (SecurityException exception) {
                    return failure("PERMISSION_DENIED", safeMessage(exception,
                            "لا تملك صلاحية تنفيذ العملية"));
                } catch (IllegalArgumentException exception) {
                    return failure("INVALID_INPUT", safeMessage(exception,
                            "البيانات المدخلة غير صالحة"));
                } catch (IllegalStateException exception) {
                    return failure("OPERATION_REJECTED", safeMessage(exception,
                            "تعذر قبول العملية"));
                } catch (RuntimeException exception) {
                    return failure("INTERNAL_ERROR", "تعذر إكمال العملية؛ لم يتم اعتماد نجاحها");
                }
            });
        } catch (RuntimeException exception) {
            return failure("BRIDGE_CLOSED", "واجهة المحاسبة غير متاحة حاليًا");
        }
        try {
            return future.get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return failure("INTERRUPTED", "تم إيقاف العملية قبل اكتمالها");
        } catch (ExecutionException exception) {
            return failure("INTERNAL_ERROR", "تعذر إكمال العملية");
        }
    }

    private static void requireText(String value, String message, int maxLength) {
        if (value == null || value.trim().isEmpty() || value.length() > maxLength) {
            throw new IllegalArgumentException(message);
        }
    }

    private static long requiredNonNegative(JSONObject payload, String key) {
        if (!payload.has(key) || payload.isNull(key)) {
            throw new IllegalArgumentException("الحقل مطلوب: " + key);
        }
        try {
            long value = payload.getLong(key);
            if (value < 0) {
                throw new IllegalArgumentException("القيمة لا يجوز أن تكون سالبة: " + key);
            }
            return value;
        } catch (JSONException exception) {
            throw new IllegalArgumentException("القيمة الرقمية غير صحيحة: " + key);
        }
    }

    private static String safeMessage(RuntimeException exception, String fallback) {
        String message = exception.getMessage();
        return message == null || message.trim().isEmpty() ? fallback : message;
    }

    private static void put(JSONObject target, String key, Object value) {
        try {
            target.put(key, value);
        } catch (JSONException exception) {
            throw new IllegalStateException("تعذر تجهيز بيانات نتيجة الجسر", exception);
        }
    }

    private static String success(JSONObject data) {
        JSONObject envelope = new JSONObject();
        try {
            envelope.put("ok", true);
            envelope.put("data", data);
            envelope.put("errorCode", JSONObject.NULL);
            envelope.put("message", "تمت العملية بنجاح");
            return envelope.toString();
        } catch (JSONException exception) {
            return failure("SERIALIZATION_ERROR", "تعذر تجهيز نتيجة العملية");
        }
    }

    private static String failure(String code, String message) {
        JSONObject envelope = new JSONObject();
        try {
            envelope.put("ok", false);
            envelope.put("data", JSONObject.NULL);
            envelope.put("errorCode", code);
            envelope.put("message", message);
            return envelope.toString();
        } catch (JSONException exception) {
            return "{\"ok\":false,\"data\":null,\"errorCode\":\"SERIALIZATION_ERROR\",\"message\":\"تعذر تجهيز النتيجة\"}";
        }
    }

    private interface BridgeOperation {
        String execute();
    }
}
