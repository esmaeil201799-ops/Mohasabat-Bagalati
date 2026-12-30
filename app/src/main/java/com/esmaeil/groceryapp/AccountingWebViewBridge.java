package com.esmaeil.groceryapp;

import android.webkit.JavascriptInterface;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * Narrow JavaScript boundary for the trusted, bundled accounting page.
 * All database work is delegated to the supplied background executor.
 */
public final class AccountingWebViewBridge {
    private static final int MAX_PAYLOAD_LENGTH = 4096;
    private static final Object IDEMPOTENCY_LOCK = new Object();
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
    public String openShift(String payloadJson) {
        return run(() -> {
            JSONObject payload = parsePayload(payloadJson);
            String cashBoxId = requiredText(payload, "cashBoxId", 128);
            long openingCash = requiredNonNegative(payload, "openingCash");
            String key = normalizeIdempotencyKey(requiredText(payload, "idempotencyKey", 64));
            String fingerprint = "cashBoxId=" + cashBoxId + ";openingCash=" + openingCash;
            return idempotent("openShift", key, fingerprint, () -> {
                WorkShift shift = new WorkShiftService(database).openShift(cashBoxId, openingCash);
                JSONObject data = new JSONObject();
                put(data, "shiftId", shift.shiftId);
                put(data, "cashBoxId", shift.cashBoxId);
                put(data, "openedAt", shift.openedAt);
                put(data, "openingCash", shift.openingCash);
                put(data, "status", shift.status);
                return success(data);
            });
        });
    }

    @JavascriptInterface
    public String checkCashRefundAvailable(String payloadJson) {
        return run(() -> {
            JSONObject payload = parsePayload(payloadJson);
            String cashBoxId = requiredText(payload, "cashBoxId", 128);
            long refundAmount = requiredNonNegative(payload, "refundAmount");
            SessionManager.require(database, SessionManager.Permission.MANAGE_WORK_SHIFT);
            new WorkShiftService(database).assertRefundAvailable(cashBoxId, refundAmount);
            JSONObject data = new JSONObject();
            put(data, "cashBoxId", cashBoxId);
            put(data, "refundAmount", refundAmount);
            put(data, "available", true);
            return success(data);
        });
    }

    @JavascriptInterface
    public String closeShift(String payloadJson) {
        return run(() -> {
            JSONObject payload = parsePayload(payloadJson);
            String shiftId = requiredText(payload, "shiftId", 128);
            long actualCash = requiredNonNegative(payload, "actualCash");
            String key = normalizeIdempotencyKey(requiredText(payload, "idempotencyKey", 64));
            String fingerprint = "shiftId=" + shiftId + ";actualCash=" + actualCash;
            return idempotent("closeShift", key, fingerprint, () -> {
                WorkShift shift = new WorkShiftService(database).closeShift(shiftId, actualCash);
                JSONObject data = new JSONObject();
                put(data, "shiftId", shift.shiftId);
                put(data, "status", shift.status);
                put(data, "closedAt", shift.closedAt);
                put(data, "expectedCash", shift.expectedCash);
                put(data, "actualCash", shift.actualCash);
                return success(data);
            });
        });
    }

    @JavascriptInterface
    public String getShiftSummary(String payloadJson) {
        return run(() -> {
            JSONObject payload = parsePayload(payloadJson);
            String shiftId = requiredText(payload, "shiftId", 128);
            AppUser actor = SessionManager.require(
                    database, SessionManager.Permission.MANAGE_WORK_SHIFT);
            WorkShift shift = database.erpDao().getWorkShift(shiftId);
            if (shift == null) throw new IllegalArgumentException("الوردية غير موجودة");
            if (!actor.userId.equals(shift.userId)
                    && !AppUser.ROLE_OWNER.equals(actor.role)
                    && !AppUser.ROLE_MANAGER.equals(actor.role)) {
                throw new SecurityException("لا تملك صلاحية قراءة هذه الوردية");
            }
            List<CashMovement> movements = database.erpDao().getCashMovementsForShift(shiftId);
            long movementTotal = 0L;
            for (CashMovement movement : movements) {
                movementTotal = Math.addExact(movementTotal, movement.amount);
            }
            long expectedCash = Math.addExact(shift.openingCash, movementTotal);
            JSONObject data = new JSONObject();
            put(data, "shiftId", shift.shiftId);
            put(data, "cashBoxId", shift.cashBoxId);
            put(data, "userId", shift.userId);
            put(data, "status", shift.status);
            put(data, "openedAt", shift.openedAt);
            put(data, "closedAt", shift.closedAt);
            put(data, "openingCash", shift.openingCash);
            put(data, "cashMovementCount", movements.size());
            put(data, "cashMovementNet", movementTotal);
            put(data, "expectedCash", shift.expectedCash == null ? expectedCash : shift.expectedCash);
            put(data, "actualCash", shift.actualCash);
            put(data, "postedJournalEntryCount",
                    database.erpDao().getPostedJournalEntriesForShift(shiftId).size());
            return success(data);
        });
    }

    @JavascriptInterface
    public String calcWorkShiftMetrics(String payloadJson) {
        return run(() -> {
            JSONObject payload = parsePayload(payloadJson);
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

    private String idempotent(String operation, String key, String fingerprint,
                              BridgeOperation action) {
        synchronized (IDEMPOTENCY_LOCK) {
            String settingKey = "bridge:workshift:idempotency:" + key;
            String previous = database.erpDao().getSetting(settingKey);
            if (previous != null) {
                try {
                    JSONObject saved = new JSONObject(previous);
                    if (!operation.equals(saved.optString("operation"))
                            || !fingerprint.equals(saved.optString("fingerprint"))) {
                        throw new IllegalStateException(
                                "مفتاح منع التكرار مستخدم لطلب مختلف");
                    }
                    return saved.getString("response");
                } catch (JSONException exception) {
                    throw new IllegalStateException("سجل منع التكرار غير صالح");
                }
            }
            String response = action.execute();
            try {
                JSONObject envelope = new JSONObject(response);
                if (envelope.optBoolean("ok", false)) {
                    JSONObject saved = new JSONObject();
                    saved.put("operation", operation);
                    saved.put("fingerprint", fingerprint);
                    saved.put("response", response);
                    database.erpDao().putSetting(settingKey, saved.toString());
                }
            } catch (JSONException exception) {
                throw new IllegalStateException("تعذر حفظ مفتاح منع التكرار");
            }
            return response;
        }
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
                } catch (ArithmeticException exception) {
                    return failure("ARITHMETIC_OVERFLOW", "تجاوزت العملية الحد الحسابي المسموح");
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

    private static JSONObject parsePayload(String payloadJson) {
        requireText(payloadJson, "بيانات الوردية مطلوبة", MAX_PAYLOAD_LENGTH);
        try {
            return new JSONObject(payloadJson);
        } catch (JSONException exception) {
            throw new IllegalArgumentException("صيغة بيانات الوردية غير صحيحة");
        }
    }

    private static String requiredText(JSONObject payload, String key, int maxLength) {
        if (!payload.has(key) || payload.isNull(key)
                || !(payload.opt(key) instanceof String)) {
            throw new IllegalArgumentException("الحقل النصي مطلوب: " + key);
        }
        String value = payload.optString(key).trim();
        requireText(value, "قيمة الحقل غير صالحة: " + key, maxLength);
        return value;
    }

    private static long requiredNonNegative(JSONObject payload, String key) {
        if (!payload.has(key) || payload.isNull(key)) {
            throw new IllegalArgumentException("الحقل مطلوب: " + key);
        }
        Object raw = payload.opt(key);
        if (!(raw instanceof Integer) && !(raw instanceof Long)) {
            throw new IllegalArgumentException("يجب أن تكون القيمة عدداً صحيحاً: " + key);
        }
        long value = ((Number) raw).longValue();
        if (value < 0) {
            throw new IllegalArgumentException("القيمة لا يجوز أن تكون سالبة: " + key);
        }
        return value;
    }

    private static String normalizeIdempotencyKey(String value) {
        requireText(value, "مفتاح منع التكرار مطلوب", 64);
        String normalized = value.trim().toLowerCase(java.util.Locale.ROOT);
        if (!normalized.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new IllegalArgumentException("مفتاح منع التكرار يجب أن يكون UUID صالحًا");
        }
        return normalized;
    }

    private static void requireText(String value, String message, int maxLength) {
        if (value == null || value.trim().isEmpty() || value.length() > maxLength) {
            throw new IllegalArgumentException(message);
        }
    }

    private static String safeMessage(RuntimeException exception, String fallback) {
        String message = exception.getMessage();
        return message == null || message.trim().isEmpty() ? fallback : message;
    }

    private static void put(JSONObject target, String key, Object value) {
        try {
            target.put(key, value == null ? JSONObject.NULL : value);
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