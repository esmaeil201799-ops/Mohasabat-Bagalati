package com.esmaeil.groceryapp;

/** Stock-ledger movements without a matching invoice line (opening stock and adjustments). */
public final class ItemStockMovementRow {
    public String referenceId;
    public String movementType;
    public String sourceType;
    public long quantityChangeScaled;
    public long quantityChange;
    public String date;
    public long issuedAt;
    public String currencyCode;
}