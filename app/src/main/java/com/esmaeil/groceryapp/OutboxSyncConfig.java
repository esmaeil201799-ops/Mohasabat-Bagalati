package com.esmaeil.groceryapp;

/** Non-secret endpoint and tenant configuration supplied at runtime, never persisted here. */
public final class OutboxSyncConfig {
    public final String endpointUrl;
    public final String tenantId;
    public final int connectTimeoutMillis;
    public final int readTimeoutMillis;

    public OutboxSyncConfig(String endpointUrl, String tenantId,
                            int connectTimeoutMillis, int readTimeoutMillis) {
        if (endpointUrl == null || !endpointUrl.startsWith("https://"))
            throw new IllegalArgumentException("A trusted HTTPS endpoint is required");
        if (tenantId == null || tenantId.trim().isEmpty())
            throw new IllegalArgumentException("tenantId is required");
        if (connectTimeoutMillis < 1 || readTimeoutMillis < 1)
            throw new IllegalArgumentException("Network timeouts must be positive");
        this.endpointUrl = endpointUrl;
        this.tenantId = tenantId.trim();
        this.connectTimeoutMillis = connectTimeoutMillis;
        this.readTimeoutMillis = readTimeoutMillis;
    }
}
