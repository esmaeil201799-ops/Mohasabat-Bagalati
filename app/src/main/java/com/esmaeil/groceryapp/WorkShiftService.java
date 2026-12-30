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

    public static String findOpenShiftId(AppDatabase database, String userId, String cashBoxId) {
        if (database == null || userId == null || userId.trim().isEmpty()
                || cashBoxId == null || cashBoxId.trim().isEmpty()) return null;
        WorkShift shift = database.erpDao().getOpenWorkShift(userId, cashBoxId);
        return shift == null ? null : shift.shiftId;
    }

    public WorkShift openShift(String cashBoxId, long openingCash) {
        requireDatabase();
        AppUser actor = SessionManager.require(database, SessionManager.Permission.MANAGE_WORK_SHIFT);
        if (cashBoxId == null || cashBoxId.trim().isEmpty() || openingCash < 0) {
            throw new IllegalArgumentException("الصندوق ورصيد الافتتاح غير صالحين");
        }
        WorkShift[] result = new WorkShift[1];
        database.runInTransaction(() -> {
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
        CashMovement[] result = new CashMovement[1];
        database.runInTransaction(() -> {
            WorkShift shift = database.erpDao().getWorkShift(shiftId);
            if (shift == null) throw new IllegalArgumentException("الوردية غير موجودة");
            if (!"OPEN".equals(shift.status)) {
                throw new IllegalStateException("لا يمكن تسجيل حركة على وردية مغلقة");
            }
            CashMovement movement = new CashMovement();
            movement.movementId = idempotencyKey.trim();
            movement.cashBoxId = shift.cashBoxId;
            movement.shiftId = shift.shiftId;
            movement.referenceType = referenceType.trim();
            movement.referenceId = referenceId.trim();
            movement.amount = amount;
            movement.createdAt = System.currentTimeMillis();
            long inserted = database.erpDao().insertCashMovementIfMissing(movement);
            if (inserted == -1L) {
                CashMovement previous = database.erpDao()
                        .getCashMovementByIdempotencyKey(movement.movementId);
                if (previous == null || !sameMovement(previous, movement)) {
                    throw new IllegalStateException("مفتاح الحركة مستخدم لطلب نقدي مختلف");
                }
                result[0] = previous;
            } else {
                result[0] = movement;
            }
        });
        return result[0];
    }

    public void assertRefundAvailable(String cashBoxId, long refundAmount) {
        requireDatabase();
        if (cashBoxId == null || cashBoxId.trim().isEmpty() || refundAmount < 0) {
            throw new IllegalArgumentException("الصندوق أو مبلغ الاسترداد غير صالح");
        }
        assertCashRefundAvailable(database.erpDao().getCashBoxBalance(cashBoxId), refundAmount);
    }

    public WorkShift closeShift(String shiftId, long actualCash) {
        requireDatabase();
        SessionManager.require(database, SessionManager.Permission.MANAGE_WORK_SHIFT);
        if (shiftId == null || shiftId.trim().isEmpty() || actualCash < 0) {
            throw new IllegalArgumentException("الوردية والرصيد الفعلي مطلوبان");
        }
        WorkShift[] result = new WorkShift[1];
        database.runInTransaction(() -> {
            WorkShift shift = database.erpDao().getWorkShift(shiftId);
            if (shift == null) throw new IllegalArgumentException("الوردية غير موجودة");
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
        });
        return result[0];
    }

    private static boolean sameMovement(CashMovement left, CashMovement right) {
        return right.shiftId.equals(left.shiftId) && right.cashBoxId.equals(left.cashBoxId)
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
