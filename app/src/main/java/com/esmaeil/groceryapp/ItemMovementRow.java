package com.esmaeil.groceryapp;

/** One posted invoice line in the item movement report. */
public final class ItemMovementRow {
    public String invoiceId;
    public String sourceType;
    public String movementLabel;
    public String counterpartyName;
    public long issuedAt;
    public String recordedAt;
    public long quantityScaled;
    public String unitName;
    public long unitPrice;
    public long lineTotal;
    public String currencyCode;
}