package com.esmaeil.groceryapp;

import java.io.IOException;

/** Supplies short-lived credentials at send time; callers must not persist returned secrets. */
public interface OutboxAuthProvider {
    String getBearerToken(OutboxSyncConfig config, String tenantId) throws IOException;
}
