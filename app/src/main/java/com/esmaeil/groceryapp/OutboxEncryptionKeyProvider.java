package com.esmaeil.groceryapp;

import javax.crypto.SecretKey;
import java.security.GeneralSecurityException;

/** Supplies the non-exportable AES key used for local Outbox payload encryption. */
public interface OutboxEncryptionKeyProvider {
    SecretKey getOrCreateKey() throws GeneralSecurityException;
}
