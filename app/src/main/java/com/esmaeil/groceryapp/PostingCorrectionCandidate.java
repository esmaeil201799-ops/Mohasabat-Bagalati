package com.esmaeil.groceryapp;

/** Read-only summary used to review documents before any correction is authorized. */
public final class PostingCorrectionCandidate {
    public String invoiceId;
    public String documentNumber;
    public String documentType;
    public String partnerId;
    public String partnerName;
    public String currencyCode;
    public long total;
    public long paid;
    public long returnedAmount;
    public String status;
    public long issuedAt;
    public String journalEntryId;
}
