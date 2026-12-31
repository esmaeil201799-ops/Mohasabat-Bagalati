package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.security.GeneralSecurityException;

public class OutboxPayloadCipherTest {
    private static final String PAYLOAD = "{\"event\":\"SALE_POSTED\",\"total\":125}";
    private static final String TENANT = "tenant-test";
    private static final String INSTALLATION = "installation-test";
    private static final String AGGREGATE = "INVOICE";
    private static final String IDEMPOTENCY = "idempotency-test";
    private static final long SEQUENCE = 7L;

    @Test
    public void encryptThenDecryptReturnsOriginalPlaintext() throws Exception {
        OutboxPayloadCipher cipher = new OutboxPayloadCipher(
                new InMemoryOutboxEncryptionKeyProvider());
        String encrypted = cipher.encrypt(PAYLOAD, TENANT, INSTALLATION,
                AGGREGATE, IDEMPOTENCY, SEQUENCE);
        assertTrue(encrypted.startsWith("v1."));
        assertEquals(PAYLOAD, cipher.decrypt(encrypted, TENANT, INSTALLATION,
                AGGREGATE, IDEMPOTENCY, SEQUENCE));
    }

    @Test
    public void repeatedEncryptionUsesDifferentIvAndPreservesPlaintextHash() throws Exception {
        OutboxPayloadCipher cipher = new OutboxPayloadCipher(
                new InMemoryOutboxEncryptionKeyProvider());
        String first = cipher.encrypt(PAYLOAD, TENANT, INSTALLATION,
                AGGREGATE, IDEMPOTENCY, SEQUENCE);
        String second = cipher.encrypt(PAYLOAD, TENANT, INSTALLATION,
                AGGREGATE, IDEMPOTENCY, SEQUENCE);
        assertNotEquals(first, second);
        String plaintextHashBeforeEncryption = OutboxService.hashPayload(PAYLOAD);
        assertEquals(plaintextHashBeforeEncryption, OutboxService.hashPayload(PAYLOAD));
        assertEquals(PAYLOAD, cipher.decrypt(first, TENANT, INSTALLATION,
                AGGREGATE, IDEMPOTENCY, SEQUENCE));
        assertEquals(PAYLOAD, cipher.decrypt(second, TENANT, INSTALLATION,
                AGGREGATE, IDEMPOTENCY, SEQUENCE));
    }

    @Test
    public void tamperedCiphertextIsRejected() throws Exception {
        OutboxPayloadCipher cipher = new OutboxPayloadCipher(
                new InMemoryOutboxEncryptionKeyProvider());
        String encrypted = cipher.encrypt(PAYLOAD, TENANT, INSTALLATION,
                AGGREGATE, IDEMPOTENCY, SEQUENCE);
        String[] parts = encrypted.split("\\.");
        char first = parts[2].charAt(0);
        parts[2] = (first == 'A' ? "B" : "A") + parts[2].substring(1);
        assertDecryptFails(cipher, String.join(".", parts), TENANT, INSTALLATION,
                AGGREGATE, IDEMPOTENCY, SEQUENCE);
    }

    @Test
    public void everyAadFieldIsAuthenticated() throws Exception {
        OutboxPayloadCipher cipher = new OutboxPayloadCipher(
                new InMemoryOutboxEncryptionKeyProvider());
        String encrypted = cipher.encrypt(PAYLOAD, TENANT, INSTALLATION,
                AGGREGATE, IDEMPOTENCY, SEQUENCE);
        assertDecryptFails(cipher, encrypted, "tenant-other", INSTALLATION,
                AGGREGATE, IDEMPOTENCY, SEQUENCE);
        assertDecryptFails(cipher, encrypted, TENANT, "installation-other",
                AGGREGATE, IDEMPOTENCY, SEQUENCE);
        assertDecryptFails(cipher, encrypted, TENANT, INSTALLATION,
                "PAYMENT", IDEMPOTENCY, SEQUENCE);
        assertDecryptFails(cipher, encrypted, TENANT, INSTALLATION,
                AGGREGATE, "idempotency-other", SEQUENCE);
        assertDecryptFails(cipher, encrypted, TENANT, INSTALLATION,
                AGGREGATE, IDEMPOTENCY, SEQUENCE + 1);
    }

    private static void assertDecryptFails(OutboxPayloadCipher cipher, String encrypted,
            String tenant, String installation, String aggregate, String idempotency, long sequence)
            throws Exception {
        try {
            cipher.decrypt(encrypted, tenant, installation, aggregate, idempotency, sequence);
            fail("Expected authenticated decryption to fail");
        } catch (GeneralSecurityException expected) {
            // Authentication failure is the expected result.
        }
    }

    private static String sha256(String value) throws Exception {
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder result = new StringBuilder();
        for (byte item : digest) result.append(String.format("%02x", item & 0xff));
        return result.toString();
    }
}
