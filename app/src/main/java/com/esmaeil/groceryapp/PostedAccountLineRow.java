package com.esmaeil.groceryapp;

/** One posted journal-line snapshot enriched with its account classification and currency. */
public final class PostedAccountLineRow {
    public String entryId;
    public String date;
    public String description;
    public String referenceType;
    public String referenceId;
    public String accountId;
    public String accountName;
    public String accountType;
    public String currencyCode;
    public long debit;
    public long credit;
}
