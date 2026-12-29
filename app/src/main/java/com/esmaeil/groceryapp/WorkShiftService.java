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

    private WorkShiftService() { }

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
