package com.esmaeil.groceryapp;

/** Aggregated debit and credit totals derived only from posted journal lines. */
public final class AccountBalanceRow {
    public String accountId;
    public String accountName;
    public String accountType;
    public String currencyCode;
    public long totalDebit;
    public long totalCredit;

    public long netDebit() {
        return FinancialMath.subtract(totalDebit, totalCredit);
    }
}
