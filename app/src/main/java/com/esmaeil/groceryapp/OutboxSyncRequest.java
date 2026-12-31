package com.esmaeil.groceryapp;

/** Immutable plaintext event request. Transport implementations must use HTTPS. */
public final class OutboxSyncRequest {
    public final String eventId, tenantId, branchId, installationId;
    public final String aggregateType, aggregateId, eventType, idempotencyKey, payloadHash, payload;
    public final long sequence, occurredAt;
    public final int payloadVersion;

    public OutboxSyncRequest(OutboxEvent event, String plaintextPayload) {
        eventId = event.eventId;
        tenantId = event.tenantId;
        branchId = event.branchId;
        installationId = event.installationId;
        aggregateType = event.aggregateType;
        aggregateId = event.aggregateId;
        eventType = event.eventType;
        idempotencyKey = event.idempotencyKey;
        payloadHash = event.payloadHash;
        payload = plaintextPayload;
        sequence = event.sequence;
        occurredAt = event.occurredAt;
        payloadVersion = event.payloadVersion;
    }
}
