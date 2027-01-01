package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

import android.content.Context;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

@RunWith(RobolectricTestRunner.class)
public class RoomBackupManagerTest {
    private static final String DATABASE = "backup-hardening-test.db";
    private static final char[] PASSWORD = "Correct-Horse-Battery-2026".toCharArray();

    @Test
    public void encryptedBackupCanBeInspectedAndRestoredAtomically() throws Exception {
        runOnWorker(() -> {
        Context context = RuntimeEnvironment.getApplication();
        context.deleteDatabase(DATABASE);
        AppDatabase source = AppDatabase.open(context, DATABASE);
        source.getOpenHelper().getWritableDatabase();
        source.erpDao().putSetting("backup.test", "before");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        RoomBackupManager.createEncryptedBackup(context, source, output, PASSWORD.clone());

        AppDatabase active = AppDatabase.open(context, DATABASE);
        active.getOpenHelper().getWritableDatabase();
        active.erpDao().putSetting("backup.test", "after");
        RoomBackupManager.RestoreCandidate candidate =
                RoomBackupManager.inspectEncryptedBackup(context,
                        new ByteArrayInputStream(output.toByteArray()), PASSWORD.clone());
        RoomBackupManager.RestoreResult restored =
                RoomBackupManager.restore(context, active, candidate);
        try {
            assertEquals("before", restored.database.erpDao().getSetting("backup.test"));
            assertEquals(15, candidate.databaseVersion);
            assertEquals(true, restored.preservedDatabase.isFile());
        } finally {
            restored.database.close();
            candidate.close();
            context.deleteDatabase(DATABASE);
            restored.preservedDatabase.delete();
            new File(restored.preservedDatabase.getPath() + "-wal").delete();
            new File(restored.preservedDatabase.getPath() + "-shm").delete();
        }
        return null;
        });
    }

    @Test
    public void closingUnusedRestoreCandidateDeletesTemporaryDatabaseAndSidecars()
            throws Exception {
        runOnWorker(() -> {
            Context context = RuntimeEnvironment.getApplication();
            context.deleteDatabase(DATABASE);
            AppDatabase source = AppDatabase.open(context, DATABASE);
            source.getOpenHelper().getWritableDatabase();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            RoomBackupManager.createEncryptedBackup(
                    context, source, output, PASSWORD.clone());
            RoomBackupManager.RestoreCandidate candidate =
                    RoomBackupManager.inspectEncryptedBackup(context,
                            new ByteArrayInputStream(output.toByteArray()), PASSWORD.clone());
            Field fileField = RoomBackupManager.RestoreCandidate.class
                    .getDeclaredField("databaseFile");
            fileField.setAccessible(true);
            File temporaryDatabase = (File) fileField.get(candidate);
            File wal = new File(temporaryDatabase.getPath() + "-wal");
            File shm = new File(temporaryDatabase.getPath() + "-shm");
            assertTrue(temporaryDatabase.isFile());
            if (!wal.exists()) assertTrue(wal.createNewFile());
            if (!shm.exists()) assertTrue(shm.createNewFile());

            candidate.close();
            assertFalse(temporaryDatabase.exists());
            assertFalse(wal.exists());
            assertFalse(shm.exists());
            context.deleteDatabase(DATABASE);
            return null;
        });
    }

    @Test
    public void tamperedCiphertextIsRejectedAndCurrentDatabaseRemainsUnchanged()
            throws Exception {
        runOnWorker(() -> {
        Context context = RuntimeEnvironment.getApplication();
        context.deleteDatabase(DATABASE);
        AppDatabase database = AppDatabase.open(context, DATABASE);
        database.getOpenHelper().getWritableDatabase();
        database.erpDao().putSetting("backup.test", "live");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        RoomBackupManager.createEncryptedBackup(context, database, output, PASSWORD.clone());

        byte[] tampered = output.toByteArray();
        tampered[tampered.length - 1] ^= 0x40;
        AppDatabase stillActive = AppDatabase.open(context, DATABASE);
        stillActive.getOpenHelper().getWritableDatabase();
        stillActive.erpDao().putSetting("backup.test", "must-survive");
        assertThrows(IOException.class, () -> RoomBackupManager.inspectEncryptedBackup(
                context, new ByteArrayInputStream(tampered), PASSWORD.clone()));
        assertEquals("must-survive", stillActive.erpDao().getSetting("backup.test"));
        stillActive.close();
        context.deleteDatabase(DATABASE);
        return null;
        });
    }

    @Test
    public void rejectsManifestWithWrongApplicationOrRoomIdentity() throws Exception {
        JSONObject wrongApp = validManifest();
        wrongApp.put("applicationId", "attacker.other.app");
        assertThrows(IOException.class, () -> BackupManifestValidator.validate(wrongApp));

        JSONObject wrongIdentity = validManifest();
        wrongIdentity.put("databaseIdentityHash", "00000000000000000000000000000000");
        assertThrows(IOException.class, () -> BackupManifestValidator.validate(wrongIdentity));
    }

    @Test
    public void acceptsAuthenticatedLegacyV14ManifestForUpgradePath() throws Exception {
        JSONObject legacy = validManifest();
        legacy.put("databaseVersion", BackupManifestValidator.ROOM_V14_VERSION);
        legacy.put("databaseIdentityHash", BackupManifestValidator.ROOM_V14_IDENTITY_HASH);
        legacy.getJSONObject("tableCounts").remove("posting_corrections");
        BackupManifestValidator.validate(legacy);

        JSONObject unsupported = new JSONObject(legacy.toString());
        unsupported.put("databaseIdentityHash", "00000000000000000000000000000000");
        assertThrows(IOException.class, () -> BackupManifestValidator.validate(unsupported));
    }

    @Test
    public void wrongPasswordIsRejectedAndLiveDatabaseRemainsUnchanged() throws Exception {
        runOnWorker(() -> {
            Context context = RuntimeEnvironment.getApplication();
            context.deleteDatabase(DATABASE);
            AppDatabase source = AppDatabase.open(context, DATABASE);
            source.getOpenHelper().getWritableDatabase();
            source.erpDao().putSetting("backup.test", "snapshot");
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            RoomBackupManager.createEncryptedBackup(
                    context, source, output, PASSWORD.clone());

            AppDatabase active = AppDatabase.open(context, DATABASE);
            active.getOpenHelper().getWritableDatabase();
            active.erpDao().putSetting("backup.test", "live-after-backup");
            assertThrows(IOException.class, () -> RoomBackupManager.inspectEncryptedBackup(
                    context, new ByteArrayInputStream(output.toByteArray()),
                    "Wrong-Password-2027".toCharArray()));
            assertEquals("live-after-backup", active.erpDao().getSetting("backup.test"));
            active.close();
            context.deleteDatabase(DATABASE);
            return null;
        });
    }

    @Test
    public void truncatedEncryptedBackupIsRejectedWithoutChangingLiveDatabase()
            throws Exception {
        runOnWorker(() -> {
            Context context = RuntimeEnvironment.getApplication();
            context.deleteDatabase(DATABASE);
            AppDatabase source = AppDatabase.open(context, DATABASE);
            source.getOpenHelper().getWritableDatabase();
            source.erpDao().putSetting("backup.test", "snapshot");
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            RoomBackupManager.createEncryptedBackup(
                    context, source, output, PASSWORD.clone());

            byte[] complete = output.toByteArray();
            byte[] truncated = Arrays.copyOf(complete, complete.length / 2);
            AppDatabase active = AppDatabase.open(context, DATABASE);
            active.getOpenHelper().getWritableDatabase();
            active.erpDao().putSetting("backup.test", "live-after-backup");
            assertThrows(IOException.class, () -> RoomBackupManager.inspectEncryptedBackup(
                    context, new ByteArrayInputStream(truncated), PASSWORD.clone()));
            assertEquals("live-after-backup", active.erpDao().getSetting("backup.test"));
            active.close();
            context.deleteDatabase(DATABASE);
            return null;
        });
    }

    private static void runOnWorker(Callable<Void> action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(action);
        Thread worker = new Thread(task, "backup-test-worker");
        worker.start();
        task.get();
    }

    private static JSONObject validManifest() throws Exception {
        JSONObject manifest = new JSONObject();
        manifest.put("formatVersion", 1);
        manifest.put("applicationId", BuildConfig.APPLICATION_ID);
        manifest.put("databaseVersion", 15);
        manifest.put("databaseIdentityHash", BackupManifestValidator.ROOM_V15_IDENTITY_HASH);
        manifest.put("createdAt", 1L);
        manifest.put("createdAtUtc", "2026-12-31T00:00:00Z");
        manifest.put("appVersion", "2.1.0");
        manifest.put("journalDebitTotal", 0L);
        manifest.put("journalCreditTotal", 0L);
        JSONObject counts = new JSONObject();
        for (String table : Arrays.asList("accounts", "journal_entries", "journal_lines", "inventory_items", "units", "stock_movements", "unit_conversions", "business_partners", "invoices", "invoice_lines", "payments", "cash_boxes", "cash_movements", "expenses", "owner_withdrawals", "app_users", "audit_events", "app_settings", "work_shifts", "legacy_archive", "item_barcodes", "return_reversals", "outbox_events", "posting_corrections")) {
            counts.put(table, 0L);
        }
        manifest.put("tableCounts", counts);
        return manifest;
    }
}
