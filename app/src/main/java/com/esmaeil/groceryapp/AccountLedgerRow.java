package com.esmaeil.groceryapp;

/** One posted general-ledger movement with its originating document reference. */
public final class AccountLedgerRow {
    public String date;
    public String description;
    public String referenceType;
    public String referenceId;
    public long debit;
    public long credit;
}
