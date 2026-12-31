package com.esmaeil.groceryapp;

/** Read-only aggregate of the existing stock ledger; does not change inventory. */
public final class ItemMovementSummary {
    public long openingQuantityScaled;
    public long purchasedQuantityScaled;
    public long soldQuantityScaled;
    public long returnedQuantityScaled;
    public long purchaseReturnedQuantityScaled;
    public long adjustmentQuantityScaled;
    public long netMovementScaled;
}