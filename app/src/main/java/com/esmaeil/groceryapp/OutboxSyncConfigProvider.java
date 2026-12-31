package com.esmaeil.groceryapp;

/** Injectable source for endpoint and tenant configuration. */
public interface OutboxSyncConfigProvider {
    OutboxSyncConfig getConfig();
}
