package com.esmaeil.groceryapp;

import java.security.GeneralSecurityException;
import java.security.SecureRandom;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/** Test-only ephemeral AES key provider; no deterministic or embedded key material. */
final class InMemoryOutboxEncryptionKeyProvider implements OutboxEncryptionKeyProvider {
    private final SecretKey key;

    InMemoryOutboxEncryptionKeyProvider() {
        try {
            KeyGenerator generator = KeyGenerator.getInstance("AES");
            generator.init(256, new SecureRandom());
            key = generator.generateKey();
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Unable to generate test AES key", failure);
        }
    }

    @Override
    public SecretKey getOrCreateKey() {
        return key;
    }
}
