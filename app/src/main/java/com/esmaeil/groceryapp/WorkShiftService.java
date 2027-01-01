package com.esmaeil.groceryapp;

/**
 * Pure, exact arithmetic and guard rules for a cash work shift.
 * All monetary values are minor units (long); overflow is rejected.
 */
public final class WorkShiftService {
    public enum DifferenceType { SHORTAGE, SURPLUS, MATCHED }

    public static final class Difference {
        public final long amount;
        public final DifferenceType type;

        private Difference(long amount, DifferenceType type) {
            this.amount = amount;
            this.type = type;
        }
    }

    private final AppDatabase database;

    private WorkShiftService() {
        this.database = null;
    }

    public WorkShiftService(AppDatabase database) {
        if (database == null) throw new IllegalArgumentException("قاعدة البيانات مطلوبة");
        this.database = database;
    }

    /** Returns a shift only when every cash movement in one transaction shares it. */
    public static String resolveCommonShiftId(String... shiftIds) {
        if (shiftIds == null || shiftIds.length == 0) return null;
        String commonShiftId = null;
        for (String shiftId : shiftIds) {
            if (shiftId == null || shiftId.trim().isEmpty()) return null;
            String normalized = shiftId.trim();
            if (commonShiftId == null) {
                commonShiftId = normalized;
            } else if (!commonShiftId.equals(normalized)) {
                return null;
            }
        }
        return commonShiftId;
    }

    public static String findOpenShiftId(AppDatabase database, String userId, String cashBoxId) {
        if (database == null || userId == null || userId.trim().isEmpty()
                || cashBoxId == null || cashBoxId.trim().isEmpty()) return null;
        WorkShift shift = database.erpDao().getOpenWorkShift(userId, cashBoxId);
        return shift == null ? null : shift.shiftId;
    }

    public WorkShift openShift(String cashBoxId, long openingCash) {
        return openShift(cashBoxId, openingCash, null, null);
    }

    /** Persists the idempotency record in the same Room transaction as shift creation. */
    public WorkShift openShift(String cashBoxId, long openingCash,
                               String idempotencyKey, String fingerprint) {
        requireDatabase();
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_WORK_SHIFT);
        if (cashBoxId == null || cashBoxId.trim().isEmpty() || openingCash < 0) {
            throw new IllegalArgumentException("الصندوق ورصيد الافتتاح غير صالحين");
        }
        WorkShift[] result = new WorkShift[1];
        database.runInTransaction(() -> {
            String previousId = readShiftIdempotency(idempotencyKey, "OPEN", fingerprint);
            if (previousId != null) {
                result[0] = database.erpDao().getWorkShift(previousId);
                if (result[0] == null) throw new IllegalStateException("سجل منع التكرار يشير إلى وردية غير موجودة");
                return;
            }
            CashBox cashBox = database.erpDao().getCashBox(cashBoxId);
            if (cashBox == null || !cashBox.isActive) {
                throw new IllegalArgumentException("الصندوق غير موجود أو غير نشط");
            }
            WorkShift existing = database.erpDao().getOpenWorkShift(actor.userId, cashBoxId);
            if (existing != null) {
                if (existing.openingCash != openingCash) {
                    throw new IllegalStateException("للمستخدم وردية مفتوحة بالفعل برصيد افتتاح مختلف");
                }
                result[0] = existing;
                saveShiftIdempotency(idempotencyKey, "OPEN", fingerprint, existing.shiftId);
                return;
            }
            WorkShift shift = new WorkShift();
            shift.shiftId = java.util.UUID.randomUUID().toString();
            shift.userId = actor.userId;
            shift.cashBoxId = cashBoxId;
            shift.openedAt = System.currentTimeMillis();
            shift.openingCash = openingCash;
            shift.status = "OPEN";
            long inserted = database.erpDao().insertWorkShiftIfMissing(shift);
            if (inserted == -1L) {
                WorkShift raced = database.erpDao().getOpenWorkShift(actor.userId, cashBoxId);
                if (raced == null || raced.openingCash != openingCash) {
                    throw new IllegalStateException("تعذر فتح الوردية بسبب تعارض متزامن");
                }
                result[0] = raced;
            } else {
                result[0] = database.erpDao().getWorkShift(shift.shiftId);
            }
            saveShiftIdempotency(idempotencyKey, "OPEN", fingerprint, result[0].shiftId);
        });
        return result[0];
    }

    public CashMovement recordCashMovement(String shiftId, String referenceType,
                                            String referenceId, long amount,
                                            String idempotencyKey) {
        requireDatabase();
        SessionManager.require(database, SessionManager.Permission.MANAGE_WORK_SHIFT);
        if (shiftId == null || shiftId.trim().isEmpty()
                || referenceType == null || referenceType.trim().isEmpty()
                || referenceId == null || referenceId.trim().isEmpty()
                || idempotencyKey == null || idempotencyKey.trim().isEmpty() || amount == 0) {
            throw new IllegalArgumentException("بيانات الحركة النقدية ومفتاح منع التكرار مطلوبة");
        }
        final String normalizedShiftId = shiftId.trim();
        final String normalizedReferenceType = referenceType.trim();
        final String normalizedReferenceId = referenceId.trim();
        final String movementKey = idempotencyKey.trim();
        final String fingerprint = "shiftId=" + normalizedShiftId
                + ";referenceType=" + normalizedReferenceType
                + ";referenceId=" + normalizedReferenceId + ";amount=" + amount;
        CashMovement[] result = new CashMovement[1];
        database.runInTransaction(() -> {
            String previousId = readShiftIdempotency(movementKey, "MOVEMENT", fingerprint);
            if (previousId != null) {
                result[0] = database.erpDao().getCashMovementByIdempotencyKey(previousId);
                if (result[0] == null || !sameMovement(result[0], createMovement(
                        normalizedShiftId, normalizedReferenceType, normalizedReferenceId,
                        amount, movementKey))) {
                    throw new IdempotencyConflictException("مفتاح الحركة مرتبط بحركة نقدية مختلفة");
                }
                return;
            }
            WorkShift shift = database.erpDao().getWorkShift(normalizedShiftId);
            if (shift == null) throw new IllegalArgumentException("الوردية غير موجودة");
            if (!"OPEN".equals(shift.status)) {
                throw new IllegalStateException("لا يمكن تسجيل حركة على وردية مغلقة");
            }
            CashMovement movement = createMovement(
                    shift.shiftId, normalizedReferenceType, normalizedReferenceId,
                    amount, movementKey);
            movement.cashBoxId = shift.cashBoxId;
            long inserted = database.erpDao().insertCashMovementIfMissing(movement);
            if (inserted == -1L) {
                CashMovement previous = database.erpDao()
                        .getCashMovementByIdempotencyKey(movement.movementId);
                if (previous == null || !sameMovement(previous, movement)) {
                    throw new IdempotencyConflictException("مفتاح الحركة مستخدم لطلب نقدي مختلف");
                }
                result[0] = previous;
            } else {
                result[0] = movement;
            }
            saveShiftIdempotency(movementKey, "MOVEMENT", fingerprint, movementKey);
        });
        return result[0];
    }

    private static CashMovement createMovement(String shiftId, String referenceType,
                                               String referenceId, long amount, String key) {
        CashMovement movement = new CashMovement();
        movement.movementId = key;
        movement.shiftId = shiftId;
        movement.referenceType = referenceType;
        movement.referenceId = referenceId;
        movement.amount = amount;
        movement.createdAt = System.currentTimeMillis();
        return movement;
    }

    public void assertRefundAvailable(String cashBoxId, long refundAmount) {
        requireDatabase();
        if (cashBoxId == null || cashBoxId.trim().isEmpty() || refundAmount < 0) {
            throw new IllegalArgumentException("الصندوق أو مبلغ الاسترداد غير صالح");
        }
        assertCashRefundAvailable(database.erpDao().getCashBoxBalance(cashBoxId), refundAmount);
    }

    public WorkShift closeShift(String shiftId, long actualCash) {
        return closeShift(shiftId, actualCash, null, null);
    }

    /** Persists the idempotency record in the same Room transaction as shift closure. */
    public WorkShift closeShift(String shiftId, long actualCash,
                                String idempotencyKey, String fingerprint) {
        requireDatabase();
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_WORK_SHIFT);
        if (shiftId == null || shiftId.trim().isEmpty() || actualCash < 0) {
            throw new IllegalArgumentException("الوردية والرصيد الفعلي مطلوبان");
        }
        WorkShift[] result = new WorkShift[1];
        database.runInTransaction(() -> {
            String previousId = readShiftIdempotency(idempotencyKey, "CLOSE", fingerprint);
            if (previousId != null) {
                WorkShift saved = database.erpDao().getWorkShift(previousId);
                if (saved == null || !"CLOSED".equals(saved.status)) {
                    throw new IllegalStateException("سجل إغلاق الوردية المحفوظ غير صالح");
                }
                if (!actor.userId.equals(saved.userId)
                        && !AppUser.ROLE_OWNER.equals(actor.role)
                        && !AppUser.ROLE_MANAGER.equals(actor.role)) {
                    throw new SecurityException("لا تملك صلاحية قراءة إغلاق وردية مستخدم آخر");
                }
                result[0] = saved;
                return;
            }
            WorkShift shift = database.erpDao().getWorkShift(shiftId);
            if (shift == null) throw new IllegalArgumentException("الوردية غير موجودة");
            if (!actor.userId.equals(shift.userId)
                    && !AppUser.ROLE_OWNER.equals(actor.role)
                    && !AppUser.ROLE_MANAGER.equals(actor.role)) {
                throw new SecurityException("لا تملك صلاحية إغلاق وردية مستخدم آخر");
            }
            assertCanClose(shift.status);
            long expected = shift.openingCash;
            for (CashMovement movement : database.erpDao().getCashMovementsForShift(shiftId)) {
                expected = Math.addExact(expected, movement.amount);
            }
            long closedAt = System.currentTimeMillis();
            if (database.erpDao().closeWorkShiftIfOpen(
                    shiftId, closedAt, expected, actualCash) != 1) {
                throw new IllegalStateException("تغيرت حالة الوردية بالتزامن؛ أعد القراءة");
            }
            result[0] = database.erpDao().getWorkShift(shiftId);
            saveShiftIdempotency(idempotencyKey, "CLOSE", fingerprint, result[0].shiftId);
        });
        return result[0];
    }

    static final class IdempotencyConflictException extends IllegalStateException {
        IdempotencyConflictException(String message) { super(message); }
    }

    private String readShiftIdempotency(String key, String operation, String fingerprint) {
        if (key == null) return null;
        String saved = database.erpDao().getSetting("workshift:idempotency:" + key);
        if (saved == null) return null;
        try {
            org.json.JSONObject value = new org.json.JSONObject(saved);
            if (!operation.equals(value.getString("operation"))
                    || !fingerprint.equals(value.getString("fingerprint"))) {
                throw new IdempotencyConflictException("مفتاح منع التكرار مستخدم لطلب وردية مختلف");
            }
            return value.getString("shiftId");
        } catch (org.json.JSONException exception) {
            throw new IllegalStateException("سجل منع التكرار للوردية غير صالح", exception);
        }
    }

    private void saveShiftIdempotency(String key, String operation,
                                      String fingerprint, String shiftId) {
        if (key == null) return;
        try {
            org.json.JSONObject value = new org.json.JSONObject();
            value.put("operation", operation);
            value.put("fingerprint", fingerprint);
            value.put("shiftId", shiftId);
            database.erpDao().putSetting("workshift:idempotency:" + key, value.toString());
        } catch (org.json.JSONException exception) {
            throw new IllegalStateException("تعذر حفظ مفتاح منع التكرار", exception);
        }
    }

    private static boolean sameMovement(CashMovement left, CashMovement right) {
        return right.shiftId.equals(left.shiftId)
                && right.referenceType.equals(left.referenceType)
                && right.referenceId.equals(left.referenceId) && right.amount == left.amount;
    }

    private void requireDatabase() {
        if (database == null) {
            throw new IllegalStateException("هذه العملية تتطلب WorkShiftService مرتبطاً بقاعدة البيانات");
        }
    }

    /** Expected cash = opening cash + receipts - payments - cash refunds. */
    public static long expectedCash(long openingCash, long receipts,
                                    long payments, long cashRefunds) {
        requireNonNegative(openingCash, "openingCash");
        requireNonNegative(receipts, "receipts");
        requireNonNegative(payments, "payments");
        requireNonNegative(cashRefunds, "cashRefunds");
        return Math.subtractExact(
                Math.subtractExact(Math.addExact(openingCash, receipts), payments),
                cashRefunds);
    }

    /** Difference is actual minus expected: negative=shortage, positive=surplus. */
    public static Difference difference(long expectedCash, long actualCash) {
        long delta = Math.subtractExact(actualCash, expectedCash);
        DifferenceType type = delta < 0 ? DifferenceType.SHORTAGE
                : delta > 0 ? DifferenceType.SURPLUS : DifferenceType.MATCHED;
        return new Difference(delta, type);
    }

    /** Call before persisting a close; caller must persist atomically with the state change. */
    public static void assertCanClose(String status) {
        if (!"OPEN".equals(status)) {
            throw new IllegalStateException("الوردية مغلقة مسبقاً ولا يمكن إغلاقها مرة أخرى");
        }
    }

    /** Reject a cash refund unless the currently available cash covers it. */
    public static void assertCashRefundAvailable(long availableCash, long refundAmount) {
        requireNonNegative(availableCash, "availableCash");
        requireNonNegative(refundAmount, "refundAmount");
        if (refundAmount > availableCash) {
            throw new IllegalStateException("رصيد الصندوق غير كافٍ للرد النقدي");
        }
    }

    private static void requireNonNegative(long amount, String name) {
        if (amount < 0) {
            throw new IllegalArgumentException(name + " must not be negative");
        }
    }
}
