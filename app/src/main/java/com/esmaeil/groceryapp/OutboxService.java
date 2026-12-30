package com.esmaeil.groceryapp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Local-only transactional Outbox enqueue. Network delivery is intentionally not implemented.
 */
public final class OutboxService {
    private final AppDatabase database;

    public OutboxService(AppDatabase database) {
        this.database = database;
    }

    public OutboxEvent enqueue(String tenantId, String branchId, String installationId,
                               String aggregateType, String aggregateId, String eventType,
                               int payloadVersion, String idempotencyKey, String payload,
                               long occurredAt) {
        requireText(tenantId, "tenantId");
        requireText(installationId, "installationId");
        requireText(aggregateType, "aggregateType");
        requireText(aggregateId, "aggregateId");
        requireText(eventType, "eventType");
        requireText(idempotencyKey, "idempotencyKey");
        if (payload == null) throw new IllegalArgumentException("payload is required");
        if (payloadVersion < 1) throw new IllegalArgumentException("payloadVersion must be positive");
        final String payloadHash = sha256(payload);
        AtomicReference<OutboxEvent> result = new AtomicReference<>();
        database.runInTransaction(() -> {
            OutboxEvent existing = database.outboxDao()
                    .findByTenantAndIdempotencyKey(tenantId, idempotencyKey);
            if (existing != null) {
                if (!existing.payloadHash.equals(payloadHash)) {
                    throw new IllegalStateException(
                            "Idempotency key was already used with a different payload");
                }
                result.set(existing);
                return;
            }
            OutboxEvent event = new OutboxEvent();
            event.eventId = UUID.randomUUID().toString();
            event.tenantId = tenantId;
            event.branchId = branchId;
            event.installationId = installationId;
            event.aggregateType = aggregateType;
            event.aggregateId = aggregateId;
            event.sequence = database.outboxDao()
                    .nextSequence(tenantId, aggregateType, aggregateId);
            event.eventType = eventType;
            event.payloadVersion = payloadVersion;
            event.payload = payload;
            event.payloadHash = payloadHash;
            event.idempotencyKey = idempotencyKey;
            event.occurredAt = occurredAt;
            event.state = "PENDING";
            event.attemptCount = 0;
            event.createdAt = System.currentTimeMillis();
            database.outboxDao().insert(event);
            result.set(event);
        });
        return result.get();
    }

    private static void requireText(String value, String name) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(name + " is required");
        }
    }

    private static String sha256(String payload) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest) hex.append(String.format("%02x", value & 0xff));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}
