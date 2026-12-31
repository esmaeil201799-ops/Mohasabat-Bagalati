package com.esmaeil.groceryapp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Local-only transactional Outbox enqueue. Payload hashes are computed from the caller's
 * normalized plaintext UTF-8 payload before encryption; delivery/networking is not implemented.
 */
public final class OutboxService {
    private final AppDatabase database;
    private final OutboxPayloadCipher payloadCipher;

    public OutboxService(AppDatabase database) {
        this(database, OutboxPayloadKeyProviders.getDefault());
    }

    /** Injectable provider keeps cryptographic tests independent of Android Keystore. */
    public OutboxService(AppDatabase database, OutboxEncryptionKeyProvider keyProvider) {
        if (database == null) throw new IllegalArgumentException("database is required");
        this.database = database;
        this.payloadCipher = new OutboxPayloadCipher(keyProvider);
    }

    public OutboxEvent enqueue(String tenantId, String branchId, String installationId,
                               String aggregateType, String aggregateId, String eventType,
                               int payloadVersion, String idempotencyKey, String payload,
                               long occurredAt) {
        SyncIdentity identity = new SyncIdentity(tenantId, installationId, branchId);
        final AtomicReference<OutboxEvent> result = new AtomicReference<>();
        database.runInTransaction(() -> result.set(enqueueWithinTransaction(identity,
                aggregateType, aggregateId, eventType, payloadVersion, idempotencyKey,
                payload, occurredAt)));
        return result.get();
    }

    /** Must be called from the caller's active Room transaction. */
    public OutboxEvent enqueueWithinTransaction(SyncIdentity identity,
            String aggregateType, String aggregateId, String eventType, int payloadVersion,
            String idempotencyKey, String payload, long occurredAt) {
        if (identity == null) throw new IllegalArgumentException("sync identity is required");
        requireText(identity.tenantId, "tenantId");
        requireText(identity.installationId, "installationId");
        requireText(aggregateType, "aggregateType");
        requireText(aggregateId, "aggregateId");
        requireText(eventType, "eventType");
        requireText(idempotencyKey, "idempotencyKey");
        if (payload == null) throw new IllegalArgumentException("payload is required");
        if (payloadVersion < 1) throw new IllegalArgumentException("payloadVersion must be positive");

        // Hash the exact normalized plaintext, never the randomized ciphertext envelope.
        String payloadHash = hashPayload(payload);
        OutboxEvent existing = database.outboxDao()
                .findByTenantAndIdempotencyKey(identity.tenantId, idempotencyKey);
        if (existing != null) {
            if (!existing.payloadHash.equals(payloadHash)) {
                throw new IllegalStateException(
                        "Idempotency key was already used with a different payload");
            }
            return existing;
        }

        OutboxEvent event = new OutboxEvent();
        event.eventId = UUID.randomUUID().toString();
        event.tenantId = identity.tenantId;
        event.branchId = identity.branchId;
        event.installationId = identity.installationId;
        event.aggregateType = aggregateType;
        event.aggregateId = aggregateId;
        event.sequence = database.outboxDao()
                .nextSequence(identity.tenantId, aggregateType, aggregateId);
        event.eventType = eventType;
        event.payloadVersion = payloadVersion;
        try {
            event.payload = payloadCipher.encrypt(payload, event.tenantId, event.installationId,
                    event.aggregateType, idempotencyKey, event.sequence);
        } catch (java.security.GeneralSecurityException failure) {
            throw new IllegalStateException("Unable to encrypt Outbox payload", failure);
        }
        event.payloadHash = payloadHash;
        event.idempotencyKey = idempotencyKey;
        event.occurredAt = occurredAt;
        event.state = "PENDING";
        event.attemptCount = 0;
        event.createdAt = System.currentTimeMillis();
        database.outboxDao().insert(event);
        return event;
    }

    public OutboxEvent enqueueWithinTransaction(String aggregateType, String aggregateId,
            String eventType, int payloadVersion, String idempotencyKey,
            String payload, long occurredAt) {
        return enqueueWithinTransaction(TenantIdentityProvider.requireIdentity(database),
                aggregateType, aggregateId, eventType, payloadVersion,
                idempotencyKey, payload, occurredAt);
    }

    private static void requireText(String value, String name) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(name + " is required");
        }
    }

    static String hashPayload(String payload) {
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
