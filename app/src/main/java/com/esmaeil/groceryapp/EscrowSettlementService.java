package com.esmaeil.groceryapp;

/** Exact, currency-scoped validation for settling amounts held in trust. */
public final class EscrowSettlementService {
    private EscrowSettlementService() {}

    public static Settlement settle(String currencyCode, long heldAmount,
                                     long releaseAmount, long refundAmount) {
        String currency = MoneyCurrency.requireSupported(currencyCode);
        if (heldAmount < 0 || releaseAmount < 0 || refundAmount < 0) {
            throw new IllegalArgumentException("مبالغ الأمانات والتسوية لا تقبل قيماً سالبة");
        }
        long settled = Math.addExact(releaseAmount, refundAmount);
        if (settled > heldAmount) {
            throw new IllegalStateException("مبلغ التسوية يتجاوز رصيد الأمانة المتاح");
        }
        return new Settlement(currency, heldAmount, releaseAmount, refundAmount,
                heldAmount - settled);
    }

    public static final class Settlement {
        public final String currencyCode;
        public final long heldAmount;
        public final long releasedAmount;
        public final long refundedAmount;
        public final long remainingAmount;

        private Settlement(String currencyCode, long heldAmount, long releasedAmount,
                           long refundedAmount, long remainingAmount) {
            this.currencyCode = currencyCode;
            this.heldAmount = heldAmount;
            this.releasedAmount = releasedAmount;
            this.refundedAmount = refundedAmount;
            this.remainingAmount = remainingAmount;
        }

        public boolean fullySettled() {
            return remainingAmount == 0;
        }
    }
}
