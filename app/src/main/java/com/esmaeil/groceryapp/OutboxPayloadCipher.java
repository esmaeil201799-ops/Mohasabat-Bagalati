package com.esmaeil.groceryapp;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import android.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Versioned AES-256-GCM envelope for Outbox payloads. */
public final class OutboxPayloadCipher {
    private static final String VERSION = "v1";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final OutboxEncryptionKeyProvider keyProvider;

    public OutboxPayloadCipher(OutboxEncryptionKeyProvider keyProvider) {
        if (keyProvider == null) throw new IllegalArgumentException("keyProvider is required");
        this.keyProvider = keyProvider;
    }

    /**
     * Cipher.init generates the GCM IV using the provider's secure RNG. This is required for
     * Android Keystore keys configured with randomized encryption; the IV is stored in-envelope.
     */
    public String encrypt(String plaintext, String tenantId, String installationId,
                          String aggregateType, String idempotencyKey, long sequence)
            throws GeneralSecurityException {
        if (plaintext == null) throw new IllegalArgumentException("payload is required");
        SecretKey key = keyProvider.getOrCreateKey();
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = cipher.getIV();
        if (iv == null || iv.length != IV_BYTES) {
            throw new GeneralSecurityException("AES-GCM provider returned an invalid IV");
        }
        cipher.updateAAD(buildAad(tenantId, installationId, aggregateType,
                idempotencyKey, sequence));
        byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
        int flags = Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING;
        return VERSION + "." + Base64.encodeToString(iv, flags) + "."
                + Base64.encodeToString(encrypted, flags);
    }

    public String decrypt(String envelope, String tenantId, String installationId,
                          String aggregateType, String idempotencyKey, long sequence)
            throws GeneralSecurityException {
        if (envelope == null) throw new GeneralSecurityException("Encrypted payload is missing");
        String[] parts = envelope.split("\\.", -1);
        if (parts.length != 3 || !VERSION.equals(parts[0])) {
            throw new GeneralSecurityException("Unsupported Outbox payload envelope");
        }
        try {
            int flags = Base64.URL_SAFE | Base64.NO_WRAP;
            byte[] iv = Base64.decode(parts[1], flags);
            byte[] ciphertext = Base64.decode(parts[2], flags);
            if (iv.length != IV_BYTES || ciphertext.length < 16) {
                throw new GeneralSecurityException("Malformed Outbox payload envelope");
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, keyProvider.getOrCreateKey(),
                    new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(buildAad(tenantId, installationId, aggregateType,
                    idempotencyKey, sequence));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformedBase64) {
            throw new GeneralSecurityException("Malformed Outbox payload envelope", malformedBase64);
        }
    }

    private static byte[] buildAad(String tenantId, String installationId,
                                   String aggregateType, String idempotencyKey, long sequence)
            throws GeneralSecurityException {
        requireText(tenantId, "tenantId");
        requireText(installationId, "installationId");
        requireText(aggregateType, "aggregateType");
        requireText(idempotencyKey, "idempotencyKey");
        if (sequence < 1) throw new IllegalArgumentException("sequence must be positive");
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream output = new DataOutputStream(bytes);
            writeField(output, tenantId);
            writeField(output, installationId);
            writeField(output, aggregateType);
            writeField(output, idempotencyKey);
            output.writeLong(sequence);
            output.flush();
            return bytes.toByteArray();
        } catch (IOException impossible) {
            throw new GeneralSecurityException("Unable to encode Outbox AAD", impossible);
        }
    }

    private static void writeField(DataOutputStream output, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        output.writeInt(bytes.length);
        output.write(bytes);
    }

    private static void requireText(String value, String name) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(name + " is required");
        }
    }
}
