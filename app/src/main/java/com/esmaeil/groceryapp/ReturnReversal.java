package com.esmaeil.groceryapp;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

@Entity(tableName = "return_reversals",
        foreignKeys = {
                @ForeignKey(entity = Invoice.class, parentColumns = "invoiceId",
                        childColumns = "originalReturnInvoiceId", onDelete = ForeignKey.RESTRICT),
                @ForeignKey(entity = Invoice.class, parentColumns = "invoiceId",
                        childColumns = "reversalInvoiceId", onDelete = ForeignKey.RESTRICT)
        },
        indices = {
                @Index(value = {"originalReturnInvoiceId"}, unique = true),
                @Index(value = {"reversalInvoiceId"}, unique = true),
                @Index(value = {"idempotencyKey"}, unique = true)
        })
public class ReturnReversal {
    @PrimaryKey
    @NonNull
    public String reversalId = "";
    @NonNull
    public String originalReturnInvoiceId = "";
    @NonNull
    public String reversalInvoiceId = "";
    @NonNull
    public String idempotencyKey = "";
    @NonNull
    public String reason = "";
    @NonNull
    public String actorUserId = "";
    public long createdAt;
}
