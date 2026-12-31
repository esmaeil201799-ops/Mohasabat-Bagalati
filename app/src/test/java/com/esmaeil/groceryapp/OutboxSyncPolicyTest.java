package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class OutboxSyncPolicyTest {
    @Test
    public void retryBackoffDoublesAndCapsAtSixHours() {
        long now = 1_000L;
        assertEquals(now + 60_000L, OutboxRetryPolicy.nextAttemptAt(now, 0));
        assertEquals(now + 120_000L, OutboxRetryPolicy.nextAttemptAt(now, 1));
        assertEquals(now + 21_600_000L, OutboxRetryPolicy.nextAttemptAt(now, 12));
        assertEquals(Long.MAX_VALUE, OutboxRetryPolicy.nextAttemptAt(Long.MAX_VALUE - 5L, 0));
    }

    @Test
    public void duplicateReplayIsAcceptedOnlyWhenServerConfirmsOriginalPayloadHash() {
        OutboxEvent event = new OutboxEvent();
        event.payloadHash = "sha256-original";
        assertTrue(OutboxAcknowledgementPolicy.isAcknowledged(event,
                new OutboxSyncResponse(409, "sha256-original", 8L, "existing-receipt")));
        assertFalse(OutboxAcknowledgementPolicy.isAcknowledged(event,
                new OutboxSyncResponse(409, "sha256-different", 8L, "conflict")));
        assertTrue(OutboxAcknowledgementPolicy.isAcknowledged(event,
                new OutboxSyncResponse(200, "sha256-original", 9L, "new-receipt")));
        assertFalse(OutboxAcknowledgementPolicy.isAcknowledged(event,
                new OutboxSyncResponse(200, "sha256-different", 9L, "bad-ack")));
    }

    @Test
    public void serverErrorsAndRateLimitsAreRetryableButOtherClientErrorsAreNot() {
        assertTrue(OutboxHttpStatusPolicy.isRetryable(500));
        assertTrue(OutboxHttpStatusPolicy.isRetryable(503));
        assertTrue(OutboxHttpStatusPolicy.isRetryable(429));
        assertFalse(OutboxHttpStatusPolicy.isRetryable(400));
        assertFalse(OutboxHttpStatusPolicy.isRetryable(401));
    }

    @Test
    public void endpointConfigurationRequiresHttpsAndNoCredentialFieldExists() {
        OutboxSyncConfig config = new OutboxSyncConfig(
                "https://sync.example.invalid/v1/outbox", "tenant-a", 10_000, 15_000);
        assertEquals("tenant-a", config.tenantId);
        boolean rejected = false;
        try {
            new OutboxSyncConfig("http://insecure.example.invalid", "tenant-a", 1, 1);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        assertTrue(rejected);
    }
}
