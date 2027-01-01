package com.esmaeil.groceryapp;

/** A posted general-ledger movement associated with one customer or supplier. */
public final class PartnerStatementRow {
    public String entryId;
    public String date;
    public String description;
    public String referenceType;
    public String referenceId;
    public String accountId;
    public String currencyCode;
    public long debit;
    public long credit;
}
