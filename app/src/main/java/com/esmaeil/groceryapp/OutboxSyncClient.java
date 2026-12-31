package com.esmaeil.groceryapp;

import java.io.IOException;

/** Injectable transport boundary; implementation owns HTTP serialization and TLS details. */
public interface OutboxSyncClient {
    OutboxSyncResponse send(OutboxSyncConfig config, String bearerToken,
                            OutboxSyncRequest request) throws IOException;
}
