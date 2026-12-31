package com.esmaeil.groceryapp;

/** Retry only transient HTTP responses; ordinary client errors are terminal. */
public final class OutboxHttpStatusPolicy {
    private OutboxHttpStatusPolicy() {}
    public static boolean isRetryable(int status) {
        return status == 429 || status >= 500 && status <= 599;
    }
}
