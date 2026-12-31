package com.esmaeil.groceryapp;

/** Exponential retry delay: 1 minute initially, capped at 6 hours. */
public final class OutboxRetryPolicy {
    private static final long BASE_DELAY_MS = 60_000L;
    private static final long MAX_DELAY_MS = 21_600_000L;
    private OutboxRetryPolicy() {}

    public static long nextAttemptAt(long now, int previousAttempts) {
        int exponent = Math.max(0, Math.min(previousAttempts, 20));
        long delay = BASE_DELAY_MS;
        for (int i = 0; i < exponent && delay < MAX_DELAY_MS; i++) {
            delay = Math.min(MAX_DELAY_MS, delay * 2L);
        }
        if (now > Long.MAX_VALUE - delay) return Long.MAX_VALUE;
        return now + delay;
    }
}
