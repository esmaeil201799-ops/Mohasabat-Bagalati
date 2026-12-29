package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;
import java.nio.charset.Charset;

public class BackupIntegrityServiceTest {
    @Test
    public void acceptsNamedJsonBackupWithMatchingSha256() {
        byte[] json = "{}".getBytes(Charset.forName("UTF-8"));
        BackupIntegrityService.Verification result = BackupIntegrityService.verifyJsonBackup(
                "mohasabat_bagalati_backup_2026-12-29.json", json,
                "44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a");
        assertEquals("mohasabat_bagalati_backup_2026-12-29.json", result.fileName);
        assertEquals(2, result.byteCount);
    }

    @Test
    public void rejectsBadNameEnvelopeAndDigest() {
        byte[] json = "{}".getBytes(java.nio.charset.Charset.forName("UTF-8"));
        expectIllegalArgument(() -> BackupIntegrityService.verifyJsonBackup(
                "../backup.json", json,
                "44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a"));
        expectIllegalArgument(() -> BackupIntegrityService.verifyJsonBackup(
                "mohasabat_bagalati_backup_2026-02-30.json", json,
                "44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a"));
        expectIllegalArgument(() -> BackupIntegrityService.verifyJsonBackup(
                "mohasabat_bagalati_backup_2026-12-29.json", "[]".getBytes(Charset.forName("UTF-8")),
                "44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a"));
        try {
            BackupIntegrityService.verifyJsonBackup(
                    "mohasabat_bagalati_backup_2026-12-29.json", json, repeatZero());
            fail("Expected checksum mismatch to be rejected");
        } catch (SecurityException expected) {
            // expected
        }
    }

    private static String repeatZero() {
        return "0000000000000000000000000000000000000000000000000000000000000000";
    }

    private static void expectIllegalArgument(Runnable action) {
        try {
            action.run();
            fail("Expected invalid backup to be rejected");
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }
}
