package com.esmaeil.groceryapp;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * Immutable audit/idempotency header for a posting correction.
 * The original posting is never deleted or edited.
 */
@Entity(tableName = "posting_corrections", indices = {
        @Index(value = {"originalDocumentType", "originalDocumentId"}, unique = true),
        @Index(value = {"idempotencyKey"}, unique = true),
        @Index(value = {"reversalDocumentId"}, unique = true)
})
public class PostingCorrectionRecord {
    public static final String STATUS_REVIEWED = "REVIEWED";
    public static final String STATUS_BLOCKED = "BLOCKED";
    public static final String STATUS_REVERSED = "REVERSED";

    @PrimaryKey
    @NonNull
    public String correctionId = "";
    @NonNull
    public String originalDocumentType = "";
    @NonNull
    public String originalDocumentId = "";
    public String reversalDocumentType;
    public String reversalDocumentId;
    @NonNull
    public String idempotencyKey = "";
    @NonNull
    public String reason = "";
    @NonNull
    public String actorUserId = "";
    @NonNull
    public String status = STATUS_REVIEWED;
    public String blockingReason;
    public long createdAt;
    public Long completedAt;
}
