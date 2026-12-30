package com.esmaeil.groceryapp;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

@Entity(tableName = "outbox_events",
        indices = {
                @Index(value = {"tenantId", "idempotencyKey"}, unique = true),
                @Index(value = {"tenantId", "aggregateType", "aggregateId", "sequence"}, unique = true),
                @Index(value = {"state", "nextAttemptAt"}),
                @Index(value = {"createdAt"})
        })
public class OutboxEvent {
    @PrimaryKey
    @NonNull
    public String eventId = "";
    @NonNull
    public String tenantId = "";
    public String branchId;
    @NonNull
    public String installationId = "";
    @NonNull
    public String aggregateType = "";
    @NonNull
    public String aggregateId = "";
    public long sequence;
    @NonNull
    public String eventType = "";
    public int payloadVersion;
    @NonNull
    public String payload = "";
    @NonNull
    public String payloadHash = "";
    @NonNull
    public String idempotencyKey = "";
    public long occurredAt;
    @NonNull
    public String state = "PENDING";
    public int attemptCount;
    public Long nextAttemptAt;
    public String lastErrorCode;
    public long createdAt;
    public Long acknowledgedAt;
    public Long serverVersion;
    public String serverReceipt;
}
