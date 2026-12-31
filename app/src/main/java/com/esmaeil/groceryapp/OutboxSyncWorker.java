package com.esmaeil.groceryapp;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.List;

/** Sends eligible events serially and never advances past an unacknowledged earlier aggregate event. */
public final class OutboxSyncWorker extends Worker {
    private static final int BATCH_SIZE = 25;
    private final AppDatabase database;

    public OutboxSyncWorker(@NonNull Context context, @NonNull WorkerParameters parameters) {
        super(context, parameters);
        database = AppDatabase.open(context);
    }

    @NonNull
    @Override
    public Result doWork() {
        final OutboxSyncRuntime.Dependencies dependencies;
        final OutboxSyncConfig config;
        try {
            dependencies = OutboxSyncRuntime.requireDependencies();
            config = dependencies.configProvider.getConfig();
            if (config == null) return Result.failure();
        } catch (RuntimeException configurationFailure) {
            return Result.failure();
        }

        OutboxPayloadCipher cipher = new OutboxPayloadCipher(OutboxPayloadKeyProviders.getDefault());
        long now = System.currentTimeMillis();
        List<OutboxEvent> events = database.outboxDao()
                .findDeliverable(config.tenantId, now, BATCH_SIZE);
        if (events.isEmpty()) {
            Long nextAttempt = database.outboxDao().earliestScheduledAttempt(config.tenantId);
            // Keep WorkManager alive until a persisted backoff deadline becomes eligible.
            return nextAttempt != null && nextAttempt > now ? Result.retry() : Result.success();
        }
        boolean retryNeeded = false;
        for (OutboxEvent event : events) {
            try {
                String plaintext = cipher.decrypt(event.payload, event.tenantId,
                        event.installationId, event.aggregateType, event.idempotencyKey,
                        event.sequence);
                if (!OutboxService.hashPayload(plaintext).equals(event.payloadHash)) {
                    database.outboxDao().markFailed(event.eventId, "LOCAL_PAYLOAD_HASH_MISMATCH");
                    continue;
                }
                String token = dependencies.authProvider.getBearerToken(config, event.tenantId);
                if (token == null || token.trim().isEmpty()) {
                    database.outboxDao().markRetry(event.eventId,
                            OutboxRetryPolicy.nextAttemptAt(System.currentTimeMillis(), event.attemptCount),
                            "AUTH_UNAVAILABLE");
                    retryNeeded = true;
                    continue;
                }
                OutboxSyncResponse response = dependencies.client.send(config, token,
                        new OutboxSyncRequest(event, plaintext));
                if (response == null) {
                    scheduleRetry(event, "EMPTY_SERVER_RESPONSE");
                    retryNeeded = true;
                } else if (OutboxAcknowledgementPolicy.isAcknowledged(event, response)) {
                    // A replay is successful only when the server confirms the same plaintext hash.
                    acknowledge(event, response);
                } else if ((response.httpStatus >= 200 && response.httpStatus < 300)
                        || response.httpStatus == 409) {
                    database.outboxDao().markFailed(event.eventId, "IDEMPOTENCY_PAYLOAD_CONFLICT");
                } else if (OutboxHttpStatusPolicy.isRetryable(response.httpStatus)) {
                    scheduleRetry(event, "HTTP_" + response.httpStatus);
                    retryNeeded = true;
                } else {
                    database.outboxDao().markFailed(event.eventId, "HTTP_" + response.httpStatus);
                }
            } catch (IOException networkFailure) {
                scheduleRetry(event, "NETWORK_IO");
                retryNeeded = true;
            } catch (GeneralSecurityException cryptoFailure) {
                database.outboxDao().markFailed(event.eventId, "PAYLOAD_AUTHENTICATION_FAILED");
            } catch (RuntimeException unexpectedFailure) {
                scheduleRetry(event, "SYNC_RUNTIME_ERROR");
                retryNeeded = true;
            }
        }
        return retryNeeded ? Result.retry() : Result.success();
    }

    private void acknowledge(OutboxEvent event, OutboxSyncResponse response) {
        if (!event.payloadHash.equals(response.acceptedPayloadHash)) {
            database.outboxDao().markFailed(event.eventId, "SERVER_PAYLOAD_HASH_MISMATCH");
            return;
        }
        database.outboxDao().markSent(event.eventId, System.currentTimeMillis(),
                response.serverVersion, response.serverReceipt);
    }

    private void scheduleRetry(OutboxEvent event, String errorCode) {
        database.outboxDao().markRetry(event.eventId,
                OutboxRetryPolicy.nextAttemptAt(System.currentTimeMillis(), event.attemptCount),
                errorCode);
    }
}
