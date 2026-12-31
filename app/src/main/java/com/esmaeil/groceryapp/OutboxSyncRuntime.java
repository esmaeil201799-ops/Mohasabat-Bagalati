package com.esmaeil.groceryapp;

/** Process-local dependency registry. Credentials are fetched per request and never stored. */
public final class OutboxSyncRuntime {
    private static volatile Dependencies dependencies;

    private OutboxSyncRuntime() {}

    public static void install(OutboxSyncConfigProvider configProvider,
                               OutboxAuthProvider authProvider,
                               OutboxSyncClient client) {
        if (configProvider == null || authProvider == null || client == null)
            throw new IllegalArgumentException("All sync dependencies are required");
        dependencies = new Dependencies(configProvider, authProvider, client);
    }

    static Dependencies requireDependencies() {
        Dependencies value = dependencies;
        if (value == null) throw new IllegalStateException("Outbox sync is not configured");
        return value;
    }

    static void clearForTests() { dependencies = null; }

    static final class Dependencies {
        final OutboxSyncConfigProvider configProvider;
        final OutboxAuthProvider authProvider;
        final OutboxSyncClient client;
        Dependencies(OutboxSyncConfigProvider configProvider, OutboxAuthProvider authProvider,
                     OutboxSyncClient client) {
            this.configProvider = configProvider;
            this.authProvider = authProvider;
            this.client = client;
        }
    }
}
