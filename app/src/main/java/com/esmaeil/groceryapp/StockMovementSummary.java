package com.esmaeil.groceryapp;

import java.util.List;

/** Immutable totals for an item's signed stock-movement ledger. */
final class StockMovementSummary {
    final long incomingScaled;
    final long outgoingScaled;
    final long currentBalanceScaled;
    final int movementCount;

    private StockMovementSummary(long incomingScaled, long outgoingScaled,
                                 long currentBalanceScaled, int movementCount) {
        this.incomingScaled = incomingScaled;
        this.outgoingScaled = outgoingScaled;
        this.currentBalanceScaled = currentBalanceScaled;
        this.movementCount = movementCount;
    }

    static StockMovementSummary from(List<StockMovement> movements, long currentBalanceScaled) {
        long incoming = 0L;
        long outgoing = 0L;
        for (StockMovement movement : movements) {
            long delta = effectiveDelta(movement);
            if (delta > 0L) {
                incoming = Math.addExact(incoming, delta);
            } else if (delta < 0L) {
                outgoing = Math.addExact(outgoing, Math.negateExact(delta));
            }
        }
        return new StockMovementSummary(incoming, outgoing, currentBalanceScaled,
                movements.size());
    }

    /**
     * Older rows may have only the whole-unit quantityChange column populated.
     * Prefer the canonical scaled value, falling back only for legacy whole-unit rows.
     */
    static long effectiveDelta(StockMovement movement) {
        if (movement == null) throw new IllegalArgumentException("حركة المخزون مطلوبة");
        if (movement.quantityChangeScaled != 0L || movement.quantityChange == 0L) {
            return movement.quantityChangeScaled;
        }
        return Math.multiplyExact(movement.quantityChange, QuantityMath.SCALE);
    }
}
