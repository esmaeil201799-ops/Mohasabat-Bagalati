package com.esmaeil.groceryapp;

/** Keeps the production provider fixed while allowing package-local unit-test injection. */
final class OutboxPayloadKeyProviders {
    private static volatile OutboxEncryptionKeyProvider testProvider;

    private OutboxPayloadKeyProviders() { }

    static OutboxEncryptionKeyProvider getDefault() {
        OutboxEncryptionKeyProvider override = testProvider;
        return override != null ? override : new AndroidKeystoreOutboxEncryptionKeyProvider();
    }

    static void setForTests(OutboxEncryptionKeyProvider provider) {
        testProvider = provider;
    }

    static void clearTestProvider() {
        testProvider = null;
    }
}
