package com.esmaeil.groceryapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import androidx.test.core.app.ApplicationProvider;
import androidx.sqlite.db.SupportSQLiteDatabase;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.Description;
import org.junit.runner.RunWith;
import org.junit.rules.TestRule;
import org.junit.runners.model.Statement;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.lang.reflect.Method;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.crypto.Cipher;
import javax.crypto.CipherOutputStream;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class RoomPersistenceTest {
    private static final String TEST_DATABASE = "room-persistence-test.db";
    private static final String MIGRATION_DATABASE = "room-migration-test.db";
    private static final String BACKUP_DATABASE = "room-backup-test.db";
    private Context context;

    @Rule
    public final TestRule runRoomWorkOffMainThread = new TestRule() {
        @Override
        public Statement apply(Statement base, Description description) {
            return new Statement() {
                @Override
                public void evaluate() throws Throwable {
                    AtomicReference<Throwable> failure = new AtomicReference<>();
                    Thread testThread = new Thread(() -> {
                        try {
                            base.evaluate();
                        } catch (Throwable throwable) {
                            failure.set(throwable);
                        }
                    }, "RoomTest-" + description.getMethodName());
                    testThread.setContextClassLoader(Thread.currentThread().getContextClassLoader());
                    testThread.start();
                    testThread.join();
                    if (failure.get() != null) {
                        throw failure.get();
                    }
                }
            };
        }
    };

    @Before
    public void setUp() {
        OutboxPayloadKeyProviders.setForTests(new InMemoryOutboxEncryptionKeyProvider());
        context = ApplicationProvider.getApplicationContext();
        context.deleteDatabase(TEST_DATABASE);
        context.deleteDatabase(MIGRATION_DATABASE);
        context.deleteDatabase(BACKUP_DATABASE);
    }

    @After
    public void tearDown() {
        OutboxPayloadKeyProviders.clearTestProvider();
        SessionManager.clear();
        context.deleteDatabase(TEST_DATABASE);
        context.deleteDatabase(MIGRATION_DATABASE);
        context.deleteDatabase(BACKUP_DATABASE);
    }

    @Test
    public void postingCorrectionReviewSearchFindsInvoiceByNumberAndPartnerNameWithoutMutation() {
        AppDatabase database = openDatabase();
        try {
            BusinessPartner partner = createPartner(database, "correction-customer-1",
                    BusinessPartner.TYPE_CUSTOMER);
            partner.name = "عميل اختبار التصحيح";
            database.erpDao().updatePartner(partner);

            Invoice invoice = new Invoice();
            invoice.invoiceId = "correction-invoice-1";
            invoice.idempotencyKey = "correction-idempotency-1";
            invoice.requestFingerprint = "correction-fingerprint-1";
            invoice.type = "SALE_CREDIT";
            invoice.partnerId = partner.partnerId;
            invoice.issuedAt = 1_798_800_000_000L;
            invoice.currencyCode = "YER";
            invoice.total = 12500L;
            invoice.paid = 2500L;
            invoice.paymentStatus = "PARTIAL";
            invoice.status = "POSTED";
            database.erpDao().insertInvoice(invoice);
            database.erpDao().putSetting("invoice_number:" + invoice.invoiceId, "SAL-00000991");

            AppUser accountant = new AppUser();
            accountant.userId = "correction-review-accountant";
            accountant.username = "correction-review-accountant";
            accountant.role = AppUser.ROLE_ACCOUNTANT;
            accountant.createdAt = System.currentTimeMillis();
            database.erpDao().insertAppUser(accountant);
            SessionManager.establish(accountant.userId);

            PostingCorrectionService service = new PostingCorrectionService(database);
            List<PostingCorrectionCandidate> byNumber = service.search("SAL-00000991");
            assertEquals(1, byNumber.size());
            assertEquals(invoice.invoiceId, byNumber.get(0).invoiceId);
            assertEquals(partner.partnerId, byNumber.get(0).partnerId);
            assertEquals(12500L, byNumber.get(0).total);
            assertEquals(2500L, byNumber.get(0).paid);

            List<PostingCorrectionCandidate> byName = service.search("عميل اختبار التصحيح");
            assertEquals(1, byName.size());
            assertEquals(invoice.invoiceId, byName.get(0).invoiceId);

            assertEquals("POSTED", database.erpDao().getInvoice(invoice.invoiceId).status);
            assertEquals(0, database.accountDao().countUnbalancedPostedJournalEntries());
        } finally {
            database.close();
        }
    }

    @Test
    public void cashierCannotSearchPostingCorrectionCandidates() {
        AppDatabase database = openDatabase();
        try {
            AppUser cashier = new AppUser();
            cashier.userId = "correction-review-cashier";
            cashier.username = "correction-review-cashier";
            cashier.role = AppUser.ROLE_CASHIER;
            cashier.createdAt = System.currentTimeMillis();
            database.erpDao().insertAppUser(cashier);
            SessionManager.establish(cashier.userId);

            boolean denied = false;
            try {
                new PostingCorrectionService(database).search("");
            } catch (SecurityException expected) {
                denied = true;
            }
            assertTrue(denied);
        } finally {
            database.close();
        }
    }

    @Test
    public void outboxDeliveryPreservesAggregateOrderAndPersistsRetryAndSentStates() {
        AppDatabase database = openDatabase();
        try {
            OutboxEvent first = deliveryEvent("delivery-first", 1L);
            OutboxEvent second = deliveryEvent("delivery-second", 2L);
            database.outboxDao().insert(first);
            database.outboxDao().insert(second);

            List<OutboxEvent> eligible = database.outboxDao()
                    .findDeliverable("room-test-tenant", System.currentTimeMillis(), 25);
            assertEquals(1, eligible.size());
            assertEquals("delivery-first", eligible.get(0).eventId);

            long retryAt = System.currentTimeMillis() + 60_000L;
            assertEquals(1, database.outboxDao().markRetry(
                    first.eventId, retryAt, "NETWORK_IO"));
            assertTrue(database.outboxDao()
                    .findDeliverable("room-test-tenant", retryAt - 1L, 25).isEmpty());
            assertEquals(1, database.outboxDao().markSent(
                    first.eventId, retryAt, 3L, "receipt-first"));

            eligible = database.outboxDao()
                    .findDeliverable("room-test-tenant", retryAt, 25);
            assertEquals(1, eligible.size());
            assertEquals("delivery-second", eligible.get(0).eventId);
        } finally {
            database.close();
        }
    }

    @Test
    public void itemMovementHistoryIsOrderedAndSeparatesIncomingOutgoingAndBalance() {
        AppDatabase database = openDatabase();
        try {
            InventoryItem item = new InventoryItem();
            item.itemId = "movement-ledger-item";
            item.itemName = "صنف سجل الحركة";
            item.quantity = 7;
            item.quantityScaled = 7_500_000L;
            item.purchasePriceAverage = 100;
            item.sellingPrice = 150;
            database.inventoryDao().insertItem(item);

            StockMovement purchase = new StockMovement();
            purchase.movementId = "movement-ledger-purchase";
            purchase.itemId = item.itemId;
            purchase.referenceId = "movement-ledger-purchase-ref";
            purchase.movementType = "PURCHASE";
            purchase.quantityChange = 5;
            purchase.quantityChangeScaled = 5_500_000L;
            purchase.date = "2026-12-01T10:00:00Z";
            database.inventoryDao().insertMovement(purchase);

            StockMovement sale = new StockMovement();
            sale.movementId = "movement-ledger-sale";
            sale.itemId = item.itemId;
            sale.referenceId = "movement-ledger-sale-ref";
            sale.movementType = "SALE";
            sale.quantityChange = -2;
            sale.quantityChangeScaled = -2_000_000L;
            sale.date = "2026-12-02T10:00:00Z";
            database.inventoryDao().insertMovement(sale);

            StockMovement adjustment = new StockMovement();
            adjustment.movementId = "movement-ledger-adjustment";
            adjustment.itemId = item.itemId;
            adjustment.referenceId = "movement-ledger-adjustment-ref";
            adjustment.movementType = "STOCK_ADJUSTMENT";
            adjustment.quantityChange = 1;
            adjustment.quantityChangeScaled = 1_000_000L;
            adjustment.date = "2026-12-03T10:00:00Z";
            database.inventoryDao().insertMovement(adjustment);

            StockMovement legacy = new StockMovement();
            legacy.movementId = "movement-ledger-legacy";
            legacy.itemId = item.itemId;
            legacy.referenceId = "movement-ledger-legacy-ref";
            legacy.movementType = "LEGACY_ADJUSTMENT";
            legacy.quantityChange = -2;
            legacy.quantityChangeScaled = 0L;
            legacy.date = "2026-12-04T10:00:00Z";
            database.inventoryDao().insertMovement(legacy);

            List<StockMovement> movements =
                    database.inventoryDao().getMovementsForItem(item.itemId);
            assertEquals(4, movements.size());
            assertEquals("movement-ledger-legacy", movements.get(0).movementId);
            assertEquals("movement-ledger-adjustment", movements.get(1).movementId);
            assertEquals("movement-ledger-sale", movements.get(2).movementId);
            assertEquals("movement-ledger-purchase", movements.get(3).movementId);

            StockMovementSummary summary =
                    StockMovementSummary.from(movements, item.quantityScaled);
            assertEquals(6_500_000L, summary.incomingScaled);
            assertEquals(4_000_000L, summary.outgoingScaled);
            assertEquals(7_500_000L, summary.currentBalanceScaled);
            assertEquals(4, summary.movementCount);
        } finally {
            database.close();
        }
    }

    @Test
    public void encryptedRoomV14BackupRestoresAndMigratesToV15WithoutLosingBalancesOrStock()
            throws Exception {
        createVersionFourteenDatabase();
        File sourceFile = context.getDatabasePath(MIGRATION_DATABASE);
        File zipFile = new File(context.getCacheDir(), "legacy-v14-backup-test.zip");
        ByteArrayOutputStream encryptedBackup = new ByteArrayOutputStream();
        String[] tables = {"accounts", "journal_entries", "journal_lines", "inventory_items",
                "units", "stock_movements", "unit_conversions", "business_partners", "invoices",
                "invoice_lines", "payments", "cash_boxes", "cash_movements", "expenses",
                "owner_withdrawals", "app_users", "audit_events", "app_settings", "work_shifts",
                "legacy_archive", "item_barcodes", "return_reversals", "outbox_events"};
        JSONObject metadata = new JSONObject();
        metadata.put("createdAt", 1703980800000L);
        metadata.put("createdAtUtc", "2023-12-31T00:00:00Z");
        metadata.put("appVersion", "2.1.0");
        metadata.put("formatVersion", BackupManifestValidator.FORMAT_VERSION);
        metadata.put("applicationId", BuildConfig.APPLICATION_ID);
        metadata.put("databaseVersion", BackupManifestValidator.ROOM_V14_VERSION);
        metadata.put("databaseIdentityHash", BackupManifestValidator.ROOM_V14_IDENTITY_HASH);
        Method databaseHashMethod = RoomBackupManager.class.getDeclaredMethod(
                "sha256", File.class);
        databaseHashMethod.setAccessible(true);
        metadata.put("databaseSha256", (String) databaseHashMethod.invoke(null, sourceFile));
        metadata.put("journalDebitTotal", 0L);
        metadata.put("journalCreditTotal", 0L);
        metadata.put("cashYER", 0L);
        metadata.put("cashSAR", 0L);
        JSONObject counts = new JSONObject();
        SQLiteDatabase raw = SQLiteDatabase.openDatabase(sourceFile.getAbsolutePath(), null,
                SQLiteDatabase.OPEN_READONLY);
        try {
            for (String table : tables) {
                try (Cursor cursor = raw.rawQuery("SELECT COUNT(*) FROM \"" + table + "\"", null)) {
                    assertTrue(cursor.moveToFirst());
                    counts.put(table, cursor.getLong(0));
                }
            }
        } finally {
            raw.close();
        }
        metadata.put("tableCounts", counts);
        BackupManifestValidator.validate(metadata);
        byte[] metadataBytes = metadata.toString().getBytes(StandardCharsets.UTF_8);
        assertTrue("metadata.json must be UTF-8 JSON without a BOM",
                metadataBytes.length > 0 && (metadataBytes[0] & 0xff) == '{');
        JSONObject metadataRoundTrip = new JSONObject(
                new String(metadataBytes, StandardCharsets.UTF_8));
        BackupManifestValidator.validate(metadataRoundTrip);
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(zipFile))) {
            zip.putNextEntry(new ZipEntry("metadata.json"));
            zip.write(metadataBytes);
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("database.sqlite"));
            try (InputStream input = new java.io.FileInputStream(sourceFile)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) zip.write(buffer, 0, read);
            }
            zip.closeEntry();
        }

        byte[] salt = new byte[16];
        byte[] nonce = new byte[12];
        SecureRandom random = new SecureRandom();
        random.nextBytes(salt);
        random.nextBytes(nonce);
        byte[] zipHash = MessageDigest.getInstance("SHA-256").digest(
                java.nio.file.Files.readAllBytes(zipFile.toPath()));
        Method deriveKey = RoomBackupManager.class.getDeclaredMethod(
                "deriveKey", char[].class, byte[].class);
        deriveKey.setAccessible(true);
        char[] password = "Legacy-V14-Backup-2027".toCharArray();
        byte[] key = (byte[]) deriveKey.invoke(null, password, salt);
        Method headerMethod = RoomBackupManager.class.getDeclaredMethod(
                "envelopeHeader", byte[].class, byte[].class, byte[].class);
        headerMethod.setAccessible(true);
        byte[] header = (byte[]) headerMethod.invoke(null, salt, nonce, zipHash);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, nonce));
        cipher.updateAAD(header);
        encryptedBackup.write(header);
        try (CipherOutputStream output = new CipherOutputStream(encryptedBackup, cipher);
             InputStream input = new java.io.FileInputStream(zipFile)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
        } finally {
            Arrays.fill(password, '\0');
            Arrays.fill(key, (byte) 0);
            zipFile.delete();
        }

        context.deleteDatabase(BACKUP_DATABASE);
        AppDatabase active = AppDatabase.open(context, BACKUP_DATABASE);
        active.getOpenHelper().getWritableDatabase();
        active.erpDao().putSetting("backup.test", "live-before-legacy-restore");
        RoomBackupManager.RestoreCandidate candidate;
        try {
            candidate = RoomBackupManager.inspectEncryptedBackup(context,
                    new ByteArrayInputStream(encryptedBackup.toByteArray()),
                    "Legacy-V14-Backup-2027".toCharArray());
        } catch (IOException error) {
            error.printStackTrace();
            Throwable cause = error;
            StringBuilder causeDetails = new StringBuilder();
            while (cause != null) {
                if (causeDetails.length() > 0) causeDetails.append(" <- ");
                causeDetails.append(cause.getClass().getSimpleName())
                        .append(": ").append(cause.getMessage());
                cause = cause.getCause();
            }
            throw new AssertionError("Room v14 encrypted backup upgrade failed: "
                    + causeDetails, error);
        }
        assertEquals(14, candidate.databaseVersion);
        assertEquals(Long.valueOf(0L), candidate.tableCounts.get("posting_corrections"));
        RoomBackupManager.RestoreResult restored = RoomBackupManager.restore(context, active, candidate);
        try {
            assertEquals(15, restored.database.getOpenHelper().getWritableDatabase().getVersion());
            try (Cursor account = restored.database.getOpenHelper().getWritableDatabase().query(
                    "SELECT balance FROM accounts WHERE accountId = 'v14-customer-balance'")) {
                assertTrue(account.moveToFirst());
                assertEquals(245000L, account.getLong(0));
            }
            try (Cursor stock = restored.database.getOpenHelper().getWritableDatabase().query(
                    "SELECT quantityScaled FROM inventory_items WHERE itemId = 'v14-stock-item'")) {
                assertTrue(stock.moveToFirst());
                assertEquals(7250000L, stock.getLong(0));
            }
            assertTrue(restored.preservedDatabase.isFile());
        } finally {
            restored.database.close();
            candidate.close();
            context.deleteDatabase(BACKUP_DATABASE);
            context.deleteDatabase(MIGRATION_DATABASE);
            restored.preservedDatabase.delete();
            new File(restored.preservedDatabase.getPath() + "-wal").delete();
            new File(restored.preservedDatabase.getPath() + "-shm").delete();
        }
    }

    @Test
    public void migrationFourteenToFifteenPreservesBalancesAndStockAndEnforcesSingleCorrection() throws Exception {
        createVersionFourteenDatabase();
        AppDatabase migrated = AppDatabase.open(context, MIGRATION_DATABASE);
        try {
            SupportSQLiteDatabase raw = migrated.getOpenHelper().getWritableDatabase();
            assertEquals(15, raw.getVersion());
            assertEquals(1, countRows(migrated, "accounts"));
            assertEquals(1, countRows(migrated, "inventory_items"));
            assertEquals(1, countRows(migrated, "stock_movements"));
            try (Cursor account = raw.query(
                    "SELECT balance FROM accounts WHERE accountId = 'v14-customer-balance'")) {
                assertTrue(account.moveToFirst());
                assertEquals(245000L, account.getLong(0));
            }
            try (Cursor stock = raw.query(
                    "SELECT quantityScaled FROM inventory_items WHERE itemId = 'v14-stock-item'")) {
                assertTrue(stock.moveToFirst());
                assertEquals(7250000L, stock.getLong(0));
            }
            try (Cursor movement = raw.query(
                    "SELECT quantityChangeScaled FROM stock_movements WHERE movementId = 'v14-stock-movement'")) {
                assertTrue(movement.moveToFirst());
                assertEquals(1250000L, movement.getLong(0));
            }

            PostingCorrectionRecord first = new PostingCorrectionRecord();
            first.correctionId = "v15-correction-one";
            first.originalDocumentType = "INVOICE";
            first.originalDocumentId = "v14-invoice-1";
            first.idempotencyKey = "v15-correction-key-one";
            first.reason = "تصحيح اختباري";
            first.actorUserId = "migration-test";
            first.createdAt = 100L;
            migrated.postingCorrectionDao().insert(first);

            PostingCorrectionRecord duplicate = new PostingCorrectionRecord();
            duplicate.correctionId = "v15-correction-two";
            duplicate.originalDocumentType = "INVOICE";
            duplicate.originalDocumentId = "v14-invoice-1";
            duplicate.idempotencyKey = "v15-correction-key-two";
            duplicate.reason = "محاولة عكس مكرر";
            duplicate.actorUserId = "migration-test";
            duplicate.createdAt = 101L;
            boolean duplicateRejected = false;
            try {
                migrated.postingCorrectionDao().insert(duplicate);
            } catch (android.database.sqlite.SQLiteConstraintException expected) {
                duplicateRejected = true;
            }
            assertTrue(duplicateRejected);
            assertEquals(1, migrated.postingCorrectionDao()
                    .countForOriginal("INVOICE", "v14-invoice-1"));
        } finally {
            migrated.close();
        }
    }

    private void createVersionFourteenDatabase() throws IOException {
        SQLiteOpenHelper legacyDatabase = new SQLiteOpenHelper(
                context, MIGRATION_DATABASE, null, 14) {
            @Override
            public void onCreate(SQLiteDatabase database) {
                try (InputStream schemaStream = RoomPersistenceTest.class.getClassLoader()
                        .getResourceAsStream("com.esmaeil.groceryapp.AppDatabase/14.json")) {
                    if (schemaStream == null) {
                        throw new IOException("Room version 14 schema resource is missing");
                    }
                    ByteArrayOutputStream schemaBytes = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = schemaStream.read(buffer)) != -1) schemaBytes.write(buffer, 0, read);
                    JSONObject exported = new JSONObject(new String(
                            schemaBytes.toByteArray(), StandardCharsets.UTF_8));
                    JSONObject schema = exported.getJSONObject("database");
                    org.json.JSONArray entities = schema.getJSONArray("entities");
                    for (int index = 0; index < entities.length(); index++) {
                        JSONObject entity = entities.getJSONObject(index);
                        database.execSQL(entity.getString("createSql").replace(
                                "${TABLE_NAME}", entity.getString("tableName")));
                    }
                    for (int index = 0; index < entities.length(); index++) {
                        org.json.JSONArray indices = entities.getJSONObject(index).optJSONArray("indices");
                        if (indices == null) continue;
                        for (int i = 0; i < indices.length(); i++) {
                            JSONObject entityIndex = indices.getJSONObject(i);
                            database.execSQL(entityIndex.getString("createSql").replace(
                                    "${TABLE_NAME}", entities.getJSONObject(index).getString("tableName")));
                        }
                    }
                    org.json.JSONArray setup = schema.getJSONArray("setupQueries");
                    for (int index = 0; index < setup.length(); index++) {
                        database.execSQL(setup.getString(index));
                    }
                    database.execSQL("INSERT INTO accounts (accountId, accountName, accountType, balance) "
                            + "VALUES ('v14-customer-balance', 'رصيد عميل قديم', 'ASSET', 245000)");
                    database.execSQL("INSERT INTO inventory_items "
                            + "(itemId, itemName, quantity, quantityScaled, purchasePriceAverage, sellingPrice, minStockAlert) "
                            + "VALUES ('v14-stock-item', 'صنف قديم', 7, 7250000, 1800, 2200, 1)");
                    database.execSQL("INSERT INTO stock_movements "
                            + "(movementId, itemId, referenceId, movementType, quantityChange, "
                            + "quantityChangeScaled, costAtTheTime, currencyCode, date) "
                            + "VALUES ('v14-stock-movement', 'v14-stock-item', 'v14-source', "
                            + "'PURCHASE', 1, 1250000, 1800, 'YER', '2026-12-30')");
                } catch (IOException | org.json.JSONException error) {
                    throw new IllegalStateException("Could not create exported Room v14 schema", error);
                }
            }

            @Override
            public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
                throw new IllegalStateException("Unexpected legacy v14 database upgrade");
            }
        };
        legacyDatabase.getWritableDatabase();
        legacyDatabase.close();
    }

    private static OutboxEvent deliveryEvent(String eventId, long sequence) {
        OutboxEvent event = new OutboxEvent();
        event.eventId = eventId;
        event.tenantId = "room-test-tenant";
        event.installationId = "room-test-installation";
        event.aggregateType = "INVOICE";
        event.aggregateId = "delivery-aggregate";
        event.sequence = sequence;
        event.eventType = "SALE_POSTED";
        event.payloadVersion = 1;
        event.payload = "test-envelope";
        event.payloadHash = "hash-" + eventId;
        event.idempotencyKey = "key-" + eventId;
        event.occurredAt = 100L + sequence;
        event.state = "PENDING";
        event.attemptCount = 0;
        event.createdAt = 100L + sequence;
        return event;
    }

    @Test
    public void outboxPayloadEncryptionKeepsRoomVersionFourteenSchemaIdentity() throws Exception {
        try (InputStream schemaStream = RoomPersistenceTest.class.getClassLoader()
                .getResourceAsStream("com.esmaeil.groceryapp.AppDatabase/14.json")) {
            assertNotNull(schemaStream);
            ByteArrayOutputStream schemaBytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = schemaStream.read(buffer)) != -1) schemaBytes.write(buffer, 0, read);
            JSONObject exported = new JSONObject(new String(
                    schemaBytes.toByteArray(), StandardCharsets.UTF_8));
            assertEquals(14, exported.getJSONObject("database").getInt("version"));
            assertEquals("d271224f312d7616b878c3fbc6b31272",
                    exported.getJSONObject("database").getString("identityHash"));
        }
    }

    @Test
    public void belowCostSaleApprovalIsRestrictedToOwnerAndManager() {
        assertTrue(SessionManager.isAllowed(AppUser.ROLE_OWNER,
                SessionManager.Permission.APPROVE_BELOW_COST_SALE));
        assertTrue(SessionManager.isAllowed(AppUser.ROLE_MANAGER,
                SessionManager.Permission.APPROVE_BELOW_COST_SALE));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_CASHIER,
                SessionManager.Permission.APPROVE_BELOW_COST_SALE));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_SALES,
                SessionManager.Permission.APPROVE_BELOW_COST_SALE));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_ACCOUNTANT,
                SessionManager.Permission.APPROVE_BELOW_COST_SALE));
    }

    @Test
    public void periodCloseRejectsPendingSaleDraftsWithoutWritingClosure() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            database.erpDao().putSetting("pending_sale:test-draft", "{}");
            boolean rejected = false;
            try {
                new PeriodCloseService(database).closeMonth("2025-01");
            } catch (IllegalStateException expected) {
                rejected = expected.getMessage().contains("فاتورة بيع معلقة");
            }
            assertTrue(rejected);
            assertNull(database.erpDao().getSetting("accounting_period_closed:2025-01"));
            assertEquals(0, database.erpDao().countAuditEventsForEntity(
                    "ACCOUNTING_PERIOD", "2025-01"));
        } finally {
            database.close();
        }
    }

    @Test
    public void periodCloseRejectsOutstandingPostedCreditInvoicesWithoutWritingClosure() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            BusinessPartner customer = new BusinessPartner();
            customer.partnerId = "period-close-credit-customer";
            customer.name = "عميل آجل لاختبار الإقفال";
            customer.type = BusinessPartner.TYPE_CUSTOMER;
            database.erpDao().insertPartner(customer);

            String debit = AccountingAccounts.account(database, "period-credit-test-debit",
                    "حساب اختبار مدين", "ASSET", MoneyCurrency.YER);
            String credit = AccountingAccounts.account(database, "period-credit-test-credit",
                    "حساب اختبار دائن", "INCOME", MoneyCurrency.YER);
            JournalEntry entry = AccountingAccounts.newEntry(database,
                    "قيد فاتورة آجل لاختبار الإقفال", "SALE_CREDIT",
                    "period-close-credit-invoice", 500);
            database.runInTransaction(() -> AccountingEngine.postLines(database, entry,
                    Arrays.asList(
                            AccountingAccounts.line(entry.entryId, debit, customer.partnerId, 500, 0),
                            AccountingAccounts.line(entry.entryId, credit, null, 0, 500))));

            Invoice invoice = new Invoice();
            invoice.invoiceId = "period-close-credit-invoice";
            invoice.idempotencyKey = "period-close-credit-invoice-key";
            invoice.requestFingerprint = "period-close-credit-invoice-fingerprint";
            invoice.type = "SALE_CREDIT";
            invoice.partnerId = customer.partnerId;
            invoice.journalEntryId = entry.entryId;
            invoice.issuedAt = System.currentTimeMillis();
            invoice.currencyCode = MoneyCurrency.YER;
            invoice.subtotal = 500;
            invoice.total = 500;
            invoice.paid = 100;
            invoice.paymentStatus = "PARTIAL";
            invoice.status = "POSTED";
            database.erpDao().insertInvoice(invoice);

            assertEquals(1, database.erpDao().countOutstandingPostedCreditSales());
            boolean rejected = false;
            try {
                new PeriodCloseService(database).closeMonth("2025-01");
            } catch (IllegalStateException expected) {
                rejected = expected.getMessage().contains("فاتورة بيع آجلة مرحلة غير مسددة");
            }
            assertTrue(rejected);
            assertNull(database.erpDao().getSetting("accounting_period_closed:2025-01"));
            assertEquals(0, database.erpDao().countAuditEventsForEntity(
                    "ACCOUNTING_PERIOD", "2025-01"));
        } finally {
            database.close();
        }
    }

    @Test
    public void postedJournalSourceReferenceCanBeResolvedToItsLines() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            String debit = AccountingAccounts.account(database, "source-link-debit",
                    "حساب مصدر مدين", "ASSET", MoneyCurrency.YER);
            String credit = AccountingAccounts.account(database, "source-link-credit",
                    "حساب مصدر دائن", "INCOME", MoneyCurrency.YER);
            database.runInTransaction(() -> {
                JournalEntry entry = AccountingAccounts.newEntry(database,
                        "قيد مصدر اختباري", "SOURCE_TEST", "source-doc-77", 77);
                AccountingEngine.postLines(database, entry, Arrays.asList(
                        AccountingAccounts.line(entry.entryId, debit, null, 77, 0),
                        AccountingAccounts.line(entry.entryId, credit, null, 0, 77)));
            });
            JournalEntry found = database.accountDao()
                    .getPostedJournalEntryByReference("SOURCE_TEST", "source-doc-77");
            assertNotNull(found);
            assertEquals(2, database.accountDao().getJournalLines(found.entryId).size());
        } finally {
            database.close();
        }
    }

    @Test
    public void closedAccountingDayBlocksLaterJournalPostingAndIsAudited() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            PeriodCloseService service = new PeriodCloseService(database);
            service.closeDay("2025-01-31");
            assertTrue(service.isDayClosed("2025-01-31"));
            boolean rejected = false;
            try {
                PeriodCloseService.assertPostingAllowed(database, "2025-01-31T12:00:00.000Z");
            } catch (IllegalStateException expected) {
                rejected = true;
            }
            assertTrue(rejected);
            assertEquals(1, database.erpDao().countAuditEventsForEntity(
                    "ACCOUNTING_DAY", "2025-01-31"));
        } finally {
            database.close();
        }
    }

    @Test
    public void closedAccountingMonthBlocksLaterJournalPostingAndIsAudited() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            PeriodCloseService service = new PeriodCloseService(database);
            service.closeMonth("2025-01");
            assertTrue(service.isMonthClosed("2025-01"));
            assertNotNull(database.erpDao().getSetting("accounting_period_closed:2025-01"));
            boolean rejected = false;
            try {
                PeriodCloseService.assertPostingAllowed(database,
                        "2025-01-31T23:59:59.000Z");
            } catch (IllegalStateException expected) {
                rejected = true;
            }
            assertTrue(rejected);
            assertEquals(1, database.erpDao().countAuditEventsForEntity(
                    "ACCOUNTING_PERIOD", "2025-01"));
            service.closeMonth("2025-01");
            assertEquals(1, database.erpDao().countAuditEventsForEntity(
                    "ACCOUNTING_PERIOD", "2025-01"));
        } finally {
            database.close();
        }
    }

    @Test
    public void periodCloseAcceptsBalancedPostedJournalsAndRecordsClosure() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            String debitAccount = AccountingAccounts.account(database, "period-test-debit",
                    "حساب اختبار مدين", "ASSET", MoneyCurrency.YER);
            String creditAccount = AccountingAccounts.account(database, "period-test-credit",
                    "حساب اختبار دائن", "LIABILITY", MoneyCurrency.YER);
            database.runInTransaction(() -> {
                JournalEntry entry = AccountingAccounts.newEntry(database,
                        "قيد اختبار متوازن", "TEST", "period-close-balanced", 100);
                AccountingEngine.postLines(database, entry, Arrays.asList(
                        AccountingAccounts.line(entry.entryId, debitAccount, null, 100, 0),
                        AccountingAccounts.line(entry.entryId, creditAccount, null, 0, 100)));
            });
            assertEquals(0, database.accountDao().countUnbalancedPostedJournalEntries());
            new PeriodCloseService(database).closeMonth("2025-01");
            assertNotNull(database.erpDao().getSetting("accounting_period_closed:2025-01"));
        } finally {
            database.close();
        }
    }

    @Test
    public void stockAdjustmentPostsBalancedJournalAndPersistsFractionalPhysicalCount() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            InventoryItem item = new InventoryItem();
            item.itemId = "stock-adjustment-fractional";
            item.itemName = "صنف تسوية";
            item.barcode = "stock-adjustment-barcode";
            item.quantity = 10;
            item.quantityScaled = 10_000_000L;
            item.purchasePriceAverage = 100;
            item.sellingPrice = 150;
            item.currencyCode = MoneyCurrency.YER;
            database.inventoryDao().insertItem(item);

            new StockAdjustmentService(database).adjustToPhysicalCount(item.itemId,
                    8_500_000L, 100, "جرد فعلي اختباري", "stock-adjustment-test-key");

            InventoryItem adjusted = database.inventoryDao().getItem(item.itemId);
            assertEquals(8_500_000L, adjusted.quantityScaled);
            StockMovement movement = database.inventoryDao().getMovementByReference(
                    "stock-adjustment-test-key", "STOCK_ADJUSTMENT");
            assertNotNull(movement);
            assertEquals(-1_500_000L, movement.quantityChangeScaled);
            JournalEntry posted = database.accountDao().getPostedJournalEntryByReference(
                    "STOCK_ADJUSTMENT", "stock-adjustment-test-key");
            assertNotNull(posted);
            assertEquals(2, database.accountDao().getJournalLines(posted.entryId).size());
            assertEquals(0, database.accountDao().countUnbalancedPostedJournalEntries());
            assertEquals(1, database.erpDao().countAuditEventsForEntity(
                    "STOCK_MOVEMENT", movement.movementId));
        } finally {
            database.close();
        }
    }

    @Test
    public void inventoryAndPartnersSurviveDatabaseCloseAndReopen() {
        AppDatabase database = openDatabase();
        try {
            InventoryItem item = new InventoryItem();
            item.itemId = "persistence-test-item";
            item.itemName = "Persistence test item";
            item.barcode = "persistence-test-barcode";
            item.quantity = 17;
            item.quantityScaled = 17_000_000L;
            item.purchasePriceAverage = 125;
            item.sellingPrice = 175;
            database.inventoryDao().insertItem(item);

            BusinessPartner customer = new BusinessPartner();
            customer.partnerId = "persistence-test-customer";
            customer.name = "Persistence test customer";
            customer.type = BusinessPartner.TYPE_CUSTOMER;
            database.erpDao().insertPartner(customer);

            BusinessPartner supplier = new BusinessPartner();
            supplier.partnerId = "persistence-test-supplier";
            supplier.name = "Persistence test supplier";
            supplier.type = BusinessPartner.TYPE_SUPPLIER;
            database.erpDao().insertPartner(supplier);
        } finally {
            database.close();
        }

        database = openDatabase();
        try {
            InventoryItem storedItem = database.inventoryDao().getItem("persistence-test-item");
            assertNotNull(storedItem);
            assertEquals(17L, storedItem.quantity);
            assertEquals(125L, storedItem.purchasePriceAverage);

            assertEquals("persistence-test-customer",
                    database.erpDao().getCustomers().get(0).partnerId);
            assertEquals("persistence-test-supplier",
                    database.erpDao().getSuppliers().get(0).partnerId);
        } finally {
            database.close();
        }
    }

    @Test
    public void systemAccountNamesUseArabicCurrencyAndRefreshLegacyLabelsWithoutChangingBalances() {
        AppDatabase database = openDatabase();
        try {
            Account legacy = new Account();
            legacy.accountId = MoneyCurrency.accountId("system-cash", MoneyCurrency.SAR);
            legacy.accountName = "الصندوق (SAR)";
            legacy.accountType = "ASSET";
            legacy.balance = 987654L;
            database.accountDao().insertAccount(legacy);

            String id = AccountingAccounts.account(database, "system-cash",
                    "الصندوق", "ASSET", MoneyCurrency.SAR);

            Account refreshed = database.accountDao().getAccount(id);
            assertEquals("الصندوق — الريال السعودي", refreshed.accountName);
            assertEquals(987654L, refreshed.balance);
            assertEquals("الريال اليمني", MoneyCurrency.displayName(MoneyCurrency.YER));
        } finally {
            database.close();
        }
    }

    @Test
    public void partnerStatementShowsOnlyPostedLinesAndKeepsSourceReference() {
        AppDatabase database = openDatabase();
        try {
            BusinessPartner customer = new BusinessPartner();
            customer.partnerId = "statement-customer";
            customer.name = "عميل كشف الحساب";
            customer.type = BusinessPartner.TYPE_CUSTOMER;
            database.erpDao().insertPartner(customer);

            Account receivables = new Account();
            receivables.accountId = "system-receivables";
            receivables.accountName = "ذمم العملاء";
            receivables.accountType = "ASSET";
            database.accountDao().insertAccount(receivables);

            Account sales = new Account();
            sales.accountId = "system-sales";
            sales.accountName = "المبيعات";
            sales.accountType = "INCOME";
            database.accountDao().insertAccount(sales);

            database.runInTransaction(() -> {
                JournalEntry entry = new JournalEntry();
                entry.entryId = "statement-entry";
                entry.date = "2026-12-12T10:00:00Z";
                entry.description = "فاتورة بيع آجلة";
                entry.referenceType = "SALE_CREDIT";
                entry.referenceId = "TEST-INVOICE-001";
                entry.totalDebit = 1250;
                entry.totalCredit = 1250;
                entry.isPosted = false;
                database.accountDao().insertJournalEntry(entry);

                JournalLine receivableLine = AccountingAccounts.line(
                        entry.entryId, receivables.accountId, customer.partnerId, 1250, 0);
                JournalLine salesLine = AccountingAccounts.line(
                        entry.entryId, sales.accountId, null, 0, 1250);
                AccountingEngine.postLines(database, entry,
                        Arrays.asList(receivableLine, salesLine));
            });

            List<PartnerStatementRow> rows =
                    database.erpDao().getPartnerStatementRows(customer.partnerId);
            assertEquals(1, rows.size());
            assertEquals("SALE_CREDIT", rows.get(0).referenceType);
            assertEquals("TEST-INVOICE-001", rows.get(0).referenceId);
            assertEquals("YER", rows.get(0).currencyCode);
            assertEquals(1250L, rows.get(0).debit);
            assertEquals(0L, rows.get(0).credit);
        } finally {
            database.close();
        }
    }

    @Test
    public void partnerBalancesKeepYerAndSarSeparateAndIgnoreDraftEntries() {
        AppDatabase database = openDatabase();
        try {
            AppUser owner = new AppUser();
            owner.userId = "reports-owner";
            owner.username = "reports-owner";
            owner.role = AppUser.ROLE_OWNER;
            owner.isActive = true;
            database.erpDao().insertAppUser(owner);
            SessionManager.establish(owner.userId);

            BusinessPartner customer = new BusinessPartner();
            customer.partnerId = "reports-customer";
            customer.name = "عميل تقارير";
            customer.type = BusinessPartner.TYPE_CUSTOMER;
            database.erpDao().insertPartner(customer);

            Account yerReceivable = new Account();
            yerReceivable.accountId = "reports-receivable-YER";
            yerReceivable.accountName = "ذمم عملاء — YER";
            yerReceivable.accountType = "ASSET";
            database.accountDao().insertAccount(yerReceivable);
            Account yerSales = new Account();
            yerSales.accountId = "reports-sales-YER";
            yerSales.accountName = "مبيعات — YER";
            yerSales.accountType = "INCOME";
            database.accountDao().insertAccount(yerSales);

            Account sarReceivable = new Account();
            sarReceivable.accountId = "reports-receivable-SAR";
            sarReceivable.accountName = "ذمم عملاء — SAR";
            sarReceivable.accountType = "ASSET";
            database.accountDao().insertAccount(sarReceivable);
            Account sarSales = new Account();
            sarSales.accountId = "reports-sales-SAR";
            sarSales.accountName = "مبيعات — SAR";
            sarSales.accountType = "INCOME";
            database.accountDao().insertAccount(sarSales);

            database.runInTransaction(() -> {
                JournalEntry yer = new JournalEntry();
                yer.entryId = "reports-yer-entry";
                yer.date = "2026-12-20T10:00:00Z";
                yer.description = "بيع آجل بالريال اليمني";
                yer.referenceType = "REPORT_TEST";
                yer.referenceId = "YER-1250";
                yer.totalDebit = 1250;
                yer.totalCredit = 1250;
                database.accountDao().insertJournalEntry(yer);
                AccountingEngine.postLines(database, yer, Arrays.asList(
                        AccountingAccounts.line(yer.entryId, yerReceivable.accountId,
                                customer.partnerId, 1250, 0),
                        AccountingAccounts.line(yer.entryId, yerSales.accountId,
                                null, 0, 1250)));

                JournalEntry sar = new JournalEntry();
                sar.entryId = "reports-sar-entry";
                sar.date = "2026-12-20T11:00:00Z";
                sar.description = "بيع آجل بالريال السعودي";
                sar.referenceType = "REPORT_TEST";
                sar.referenceId = "SAR-35";
                sar.totalDebit = 35;
                sar.totalCredit = 35;
                database.accountDao().insertJournalEntry(sar);
                AccountingEngine.postLines(database, sar, Arrays.asList(
                        AccountingAccounts.line(sar.entryId, sarReceivable.accountId,
                                customer.partnerId, 35, 0),
                        AccountingAccounts.line(sar.entryId, sarSales.accountId,
                                null, 0, 35)));

                JournalEntry draft = new JournalEntry();
                draft.entryId = "reports-draft-entry";
                draft.date = "2026-12-20T12:00:00Z";
                draft.description = "قيد غير مرحّل";
                draft.referenceType = "REPORT_TEST_DRAFT";
                draft.referenceId = "DRAFT-900";
                draft.totalDebit = 900;
                draft.totalCredit = 900;
                database.accountDao().insertJournalEntry(draft);
                database.accountDao().insertJournalLines(Arrays.asList(
                        AccountingAccounts.line(draft.entryId, yerReceivable.accountId,
                                customer.partnerId, 900, 0),
                        AccountingAccounts.line(draft.entryId, yerSales.accountId,
                                null, 0, 900)));
            });

            java.util.Map<String, Long> balances =
                    new PartnerBalanceService(database).getPostedBalances(customer.partnerId);
            assertEquals(Long.valueOf(1250), balances.get(MoneyCurrency.YER));
            assertEquals(Long.valueOf(35), balances.get(MoneyCurrency.SAR));

            PartnerBalanceSnapshot sarSnapshot = new PartnerBalanceService(database)
                    .getSnapshotAtEntry(customer.partnerId, "reports-sar-entry");
            assertEquals(Long.valueOf(1250), sarSnapshot.previous.get(MoneyCurrency.YER));
            assertEquals(Long.valueOf(0), sarSnapshot.previous.get(MoneyCurrency.SAR));
            assertEquals(Long.valueOf(1250), sarSnapshot.current.get(MoneyCurrency.YER));
            assertEquals(Long.valueOf(35), sarSnapshot.current.get(MoneyCurrency.SAR));

            PartnerBalanceSnapshot yerSnapshot = new PartnerBalanceService(database)
                    .getSnapshotAtEntry(customer.partnerId, "reports-yer-entry");
            assertEquals(Long.valueOf(0), yerSnapshot.previous.get(MoneyCurrency.YER));
            assertEquals(Long.valueOf(1250), yerSnapshot.current.get(MoneyCurrency.YER));
            assertEquals(0, database.accountDao().countUnbalancedPostedJournalEntries());
        } finally {
            SessionManager.clear();
            database.close();
        }
    }

    @Test
    public void accountBalancesAreCalculatedFromPostedJournalLinesOnly() {
        AppDatabase database = openDatabase();
        try {
            Account cash = new Account();
            cash.accountId = "test-cash-balance";
            cash.accountName = "الصندوق";
            cash.accountType = "ASSET";
            database.accountDao().insertAccount(cash);

            Account sales = new Account();
            sales.accountId = "test-sales-balance";
            sales.accountName = "المبيعات";
            sales.accountType = "INCOME";
            database.accountDao().insertAccount(sales);

            database.runInTransaction(() -> {
                JournalEntry posted = new JournalEntry();
                posted.entryId = "posted-900-entry";
                posted.date = "2026-12-12T12:00:00Z";
                posted.description = "قيد مرحّل للاختبار";
                posted.referenceType = "TEST_POSTED";
                posted.referenceId = "POSTED-900";
                posted.totalDebit = 900;
                posted.totalCredit = 900;
                posted.isPosted = false;
                database.accountDao().insertJournalEntry(posted);
                AccountingEngine.postLines(database, posted, Arrays.asList(
                        AccountingAccounts.line(posted.entryId, cash.accountId, null, 900, 0),
                        AccountingAccounts.line(posted.entryId, sales.accountId, null, 0, 900)));

                JournalEntry draft = new JournalEntry();
                draft.entryId = "unposted-700-entry";
                draft.date = "2026-12-12T12:01:00Z";
                draft.description = "قيد غير مرحّل للاختبار";
                draft.referenceType = "TEST_DRAFT";
                draft.referenceId = "DRAFT-700";
                draft.totalDebit = 700;
                draft.totalCredit = 700;
                draft.isPosted = false;
                database.accountDao().insertJournalEntry(draft);
                database.accountDao().insertJournalLines(Arrays.asList(
                        AccountingAccounts.line(draft.entryId, cash.accountId, null, 700, 0),
                        AccountingAccounts.line(draft.entryId, sales.accountId, null, 0, 700)));
            });

            List<AccountBalanceRow> balances = database.accountDao().getPostedAccountBalances();
            AccountBalanceRow cashBalance = null;
            AccountBalanceRow salesBalance = null;
            for (AccountBalanceRow row : balances) {
                if (cash.accountId.equals(row.accountId)) cashBalance = row;
                if (sales.accountId.equals(row.accountId)) salesBalance = row;
            }
            assertNotNull(cashBalance);
            assertNotNull(salesBalance);
            assertEquals(900L, cashBalance.totalDebit);
            assertEquals(0L, cashBalance.totalCredit);
            assertEquals(0L, salesBalance.totalDebit);
            assertEquals(900L, salesBalance.totalCredit);
            assertEquals(900L, cashBalance.netDebit());
            assertEquals(1, database.accountDao().getPostedAccountLedger(cash.accountId).size());
            assertEquals("POSTED-900",
                    database.accountDao().getPostedAccountLedger(cash.accountId).get(0).referenceId);
        } finally {
            database.close();
        }
    }

    @Test
    public void migrationFromVersionFourPreservesInventoryAndJournalData() {
        createVersionFourDatabase();

        AppDatabase database = openDatabase();
        try {
            InventoryItem item = database.inventoryDao().getItem("legacy-item");
            assertNotNull(item);
            assertEquals(31L, item.quantity);
            assertEquals(31_000_000L, item.quantityScaled);

            StockMovement movement = database.inventoryDao().getMovementById("legacy-movement");
            assertNotNull(movement);
            assertEquals(-4L, movement.quantityChange);
            assertEquals(-4_000_000L, movement.quantityChangeScaled);

            Cursor journalLines = database.getOpenHelper().getReadableDatabase().query(
                    "SELECT entryId, accountId, partnerId, debit, credit "
                            + "FROM journal_lines WHERE lineId = 'legacy-line'");
            try {
                assertTrue(journalLines.moveToFirst());
                assertEquals("legacy-entry", journalLines.getString(0));
                assertEquals("legacy-account", journalLines.getString(1));
                assertNull(journalLines.getString(2));
                assertEquals(31L, journalLines.getLong(3));
                assertEquals(0L, journalLines.getLong(4));
            } finally {
                journalLines.close();
            }
        } finally {
            database.close();
        }
    }

    @Test
    public void encryptedBackupIsVerifiedInTemporaryRoomAndRestorePreservesOldDatabase()
            throws Exception {
        AppDatabase backupDatabase = AppDatabase.open(context, BACKUP_DATABASE);
        insertInventoryItem(backupDatabase, "backup-snapshot-item", 12, 35, 60);
        ByteArrayOutputStream archive = new ByteArrayOutputStream();
        RoomBackupManager.BackupResult created = RoomBackupManager.createEncryptedBackup(
                context, backupDatabase, archive, "backup-passphrase-2026".toCharArray());
        assertEquals(64, created.archiveSha256.length());

        AppDatabase current = AppDatabase.open(context, BACKUP_DATABASE);
        insertInventoryItem(current, "newer-device-item", 7, 45, 80);
        byte[] damagedArchive = archive.toByteArray();
        damagedArchive[damagedArchive.length - 1] ^= 1;
        try {
            RoomBackupManager.inspectEncryptedBackup(context,
                    new ByteArrayInputStream(damagedArchive),
                    "backup-passphrase-2026".toCharArray());
            throw new AssertionError("A modified encrypted archive was accepted");
        } catch (IOException expected) {
            assertNotNull(current.inventoryDao().getItem("newer-device-item"));
        }

        RoomBackupManager.RestoreCandidate candidate =
                RoomBackupManager.inspectEncryptedBackup(context,
                        new ByteArrayInputStream(archive.toByteArray()),
                        "backup-passphrase-2026".toCharArray());
        assertEquals(AppDatabase.SCHEMA_VERSION, candidate.databaseVersion);
        assertEquals(Long.valueOf(1), candidate.tableCounts.get("inventory_items"));

        RoomBackupManager.RestoreResult restored =
                RoomBackupManager.restore(context, current, candidate);
        try {
            assertNotNull(restored.database.inventoryDao().getItem("backup-snapshot-item"));
            assertNull(restored.database.inventoryDao().getItem("newer-device-item"));
            assertTrue(restored.preservedDatabase.isFile());

            String preservedName = restored.preservedDatabase.getName();
            AppDatabase preserved = AppDatabase.open(context, preservedName);
            try {
                assertNotNull(preserved.inventoryDao().getItem("backup-snapshot-item"));
                assertNotNull(preserved.inventoryDao().getItem("newer-device-item"));
            } finally {
                preserved.close();
            }
            assertTrue(context.deleteDatabase(preservedName));
            new File(restored.preservedDatabase.getPath() + "-wal").delete();
            new File(restored.preservedDatabase.getPath() + "-shm").delete();
        } finally {
            restored.database.close();
            candidate.close();
        }
    }

    @Test
    public void migrationFromVersionSixAddsLogicalDeleteWithoutChangingExistingRows()
            throws IOException {
        createVersionSixDatabase();
        SQLiteDatabase versionSix = SQLiteDatabase.openDatabase(
                context.getDatabasePath(MIGRATION_DATABASE).getPath(), null,
                SQLiteDatabase.OPEN_READWRITE);
        versionSix.execSQL("INSERT INTO inventory_items "
                + "(itemId, itemName, barcode, category, baseUnitId, quantity, "
                + "purchasePriceAverage, sellingPrice, minStockAlert, expiryDate) "
                + "VALUES ('v6-item', 'Version six item', NULL, 'General', NULL, 9, 15, 20, 0, NULL)");
        versionSix.close();

        AppDatabase database = AppDatabase.open(context, MIGRATION_DATABASE);
        try {
            InventoryItem retained = database.inventoryDao().getItem("v6-item");
            assertNotNull(retained);
            assertTrue(retained.isActive);
            assertEquals(9L, retained.quantity);
            assertEquals(0, database.erpDao().countLegacyRecords("inventory"));
        } finally {
            database.close();
        }
    }

    @Test
    public void migrationsThroughVersionElevenPreserveUserStockAndAddBarcodeHistory()
            throws IOException {
        createVersionSixDatabase();
        SQLiteDatabase versionSix = SQLiteDatabase.openDatabase(
                context.getDatabasePath(MIGRATION_DATABASE).getPath(), null,
                SQLiteDatabase.OPEN_READWRITE);
        versionSix.execSQL("INSERT INTO app_users "
                + "(userId, username, role, pinSalt, pinVerifier, isActive, createdAt) "
                + "VALUES ('legacy-user', 'legacy', 'OWNER', X'01', X'02', 1, 123)");
        versionSix.execSQL("INSERT INTO inventory_items "
                + "(itemId, itemName, barcode, category, baseUnitId, quantity, "
                + "purchasePriceAverage, sellingPrice, minStockAlert, expiryDate) "
                + "VALUES ('scaled-legacy-item', 'Legacy stock', 'legacy-scaled-barcode', 'General', "
                + "NULL, 9, 15, 20, 0, NULL)");
        versionSix.close();

        AppDatabase database = AppDatabase.open(context, MIGRATION_DATABASE);
        SupportSQLiteDatabase migrated = database.getOpenHelper().getWritableDatabase();

        Cursor user = migrated.query("SELECT userId, username, failedPinAttempts, "
                + "pinLockedUntil, recoverySalt FROM app_users WHERE userId = 'legacy-user'");
        try {
            assertTrue(user.moveToFirst());
            assertEquals("legacy-user", user.getString(0));
            assertEquals("legacy", user.getString(1));
            assertEquals(0, user.getInt(2));
            assertEquals(0L, user.getLong(3));
            assertNull(user.getBlob(4));
        } finally {
            user.close();
        }

        Cursor inventory = migrated.query("SELECT quantity, quantityScaled, currencyCode "
                + "FROM inventory_items WHERE itemId = 'scaled-legacy-item'");
        try {
            assertTrue(inventory.moveToFirst());
            assertEquals(9L, inventory.getLong(0));
            assertEquals(9_000_000L, inventory.getLong(1));
            assertEquals("YER", inventory.getString(2));
        } finally {
            inventory.close();
        }

        Cursor invoiceColumns = migrated.query("PRAGMA table_info(invoices)");
        boolean hasCurrency = false;
        boolean hasReturns = false;
        try {
            while (invoiceColumns.moveToNext()) {
                String column = invoiceColumns.getString(1);
                hasCurrency |= "currencyCode".equals(column);
                hasReturns |= "returnedAmount".equals(column);
            }
        } finally {
            invoiceColumns.close();
        }
        Cursor lineColumns = migrated.query("PRAGMA table_info(invoice_lines)");
        boolean hasEnteredScaled = false;
        boolean hasFactorScaled = false;
        boolean hasBaseScaled = false;
        try {
            while (lineColumns.moveToNext()) {
                String column = lineColumns.getString(1);
                hasEnteredScaled |= "enteredQuantityScaled".equals(column);
                hasFactorScaled |= "conversionFactorScaled".equals(column);
                hasBaseScaled |= "baseQuantityScaled".equals(column);
            }
        } finally {
            lineColumns.close();
        }
        assertTrue(hasCurrency);
        assertTrue(hasReturns);
        assertTrue(hasEnteredScaled);
        assertTrue(hasFactorScaled);
        assertTrue(hasBaseScaled);

        Cursor selectedUnitColumns = migrated.query("PRAGMA table_info(invoice_lines)");
        boolean hasSelectedUnitId = false;
        boolean hasSelectedUnitName = false;
        try {
            while (selectedUnitColumns.moveToNext()) {
                hasSelectedUnitId |= "selectedUnitId".equals(selectedUnitColumns.getString(1));
                hasSelectedUnitName |= "selectedUnitName".equals(selectedUnitColumns.getString(1));
            }
        } finally {
            selectedUnitColumns.close();
        }
        assertTrue(hasSelectedUnitId);
        assertTrue(hasSelectedUnitName);

        Cursor conversionColumns = migrated.query("PRAGMA table_info(unit_conversions)");
        boolean hasActiveConversion = false;
        try {
            while (conversionColumns.moveToNext()) {
                hasActiveConversion |= "isActive".equals(conversionColumns.getString(1));
            }
        } finally {
            conversionColumns.close();
        }
        assertTrue(hasActiveConversion);

        Cursor barcode = migrated.query("SELECT itemId, barcode, isActive FROM item_barcodes "
                + "WHERE barcode = 'legacy-scaled-barcode'");
        try {
            assertTrue(barcode.moveToFirst());
            assertEquals("scaled-legacy-item", barcode.getString(0));
            assertEquals("legacy-scaled-barcode", barcode.getString(1));
            assertEquals(1, barcode.getInt(2));
        } finally {
            barcode.close();
        }

        ItemBarcode additional = new ItemBarcode();
        additional.barcodeId = "scaled-item-extra-barcode";
        additional.itemId = "scaled-legacy-item";
        additional.barcode = "extra-scaled-barcode";
        additional.createdAt = 456;
        database.inventoryDao().insertBarcode(additional);
        assertEquals("scaled-legacy-item",
                database.inventoryDao().getItemByBarcode("extra-scaled-barcode").itemId);
        assertEquals(2, database.inventoryDao().getBarcodesForItem("scaled-legacy-item").size());
        assertEquals(1, database.inventoryDao().disableBarcode(additional.barcodeId));
        assertNull(database.inventoryDao().getItemByBarcode("extra-scaled-barcode"));
        assertEquals(2, database.inventoryDao().getBarcodesForItem("scaled-legacy-item").size());
        database.close();
    }

    @Test
    public void ownerPinIsDerivedAndRecoveryCodeRotatesAfterUse() {
        AppDatabase database = openDatabase();
        try {
            AuthService auth = new AuthService(database);
            String firstRecoveryCode = auth.createOwner("Owner", "123456".toCharArray());
            AppUser owner = database.erpDao().getAppUserByUsername("owner");
            assertNotNull(owner);
            assertFalse(java.util.Arrays.equals("123456".getBytes(), owner.pinVerifier));
            assertEquals(32, owner.pinVerifier.length);

            SessionManager.clear();
            try {
                auth.login("owner", "000000".toCharArray());
                throw new AssertionError("Invalid PIN was accepted");
            } catch (IllegalArgumentException expected) {
                // Expected invalid credentials.
            }
            auth.login("owner", "123456".toCharArray());
            SessionManager.clear();
            String secondRecoveryCode = auth.recoverPin(
                    "owner", firstRecoveryCode, "654321".toCharArray());

            SessionManager.clear();
            try {
                auth.recoverPin("owner", firstRecoveryCode, "111111".toCharArray());
                throw new AssertionError("A consumed recovery code was accepted");
            } catch (IllegalArgumentException expected) {
                // Recovery codes are single-use.
            }
            auth.recoverPin("owner", secondRecoveryCode, "222222".toCharArray());
            SessionManager.clear();
            auth.login("owner", "222222".toCharArray());
        } finally {
            SessionManager.clear();
            database.close();
        }
    }

    @Test
    public void managerIsBlockedFromOwnerOnlyBackupOperations() {
        AppDatabase database = openDatabase();
        try {
            AuthService auth = new AuthService(database);
            auth.createOwner("owner", "123456".toCharArray());
            auth.createStaffUser("manager", "654321".toCharArray(), AppUser.ROLE_MANAGER);
            SessionManager.clear();
            auth.login("manager", "654321".toCharArray());
            boolean denied = false;
            try {
                SessionManager.require(database, SessionManager.Permission.MANAGE_BACKUPS);
            } catch (SecurityException expected) {
                denied = true;
            }
            assertTrue(denied);
        } finally {
            SessionManager.clear();
            database.close();
        }
    }

    @Test
    public void cashAndCreditSalesPostInvoiceStockMovementAndBalancedJournal() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            insertInventoryItem(database, "cash-sale-item", 4, 50, 100);
            String cashKey = "cash-sale-once";
            Invoice cashInvoice = new SaleService(database).postSale(
                    "cash-sale-item", 2, false, null, cashKey);
            assertEquals("POSTED", cashInvoice.status);
            assertEquals(200L, cashInvoice.total);
            assertEquals(200L, cashInvoice.paid);
            assertEquals(2L, database.inventoryDao().getItem("cash-sale-item").quantity);
            assertNotNull(database.inventoryDao().getMovementByReference(
                    cashInvoice.invoiceId, "SALE"));
            assertEquals(1, countRows(database, "invoices"));
            assertEquals(1, countRows(database, "payments"));
            assertEquals(1, countRows(database, "cash_movements"));
            assertBalancedJournal(database, cashInvoice.journalEntryId);

            Invoice repeated = new SaleService(database).postSale(
                    "cash-sale-item", 2, false, null, cashKey);
            assertEquals(cashInvoice.invoiceId, repeated.invoiceId);
            assertEquals(2L, database.inventoryDao().getItem("cash-sale-item").quantity);
            assertEquals(2_000_000L,
                    database.inventoryDao().getItem("cash-sale-item").quantityScaled);
            InvoiceLine soldScaledLine = database.erpDao().getInvoiceLines(cashInvoice.invoiceId).get(0);
            assertEquals(2_000_000L, soldScaledLine.enteredQuantityScaled);
            assertEquals(2_000_000L, soldScaledLine.baseQuantityScaled);
            assertEquals(-2_000_000L, database.inventoryDao()
                    .getMovementByReference(cashInvoice.invoiceId, "SALE").quantityChangeScaled);
            assertEquals(1, countRows(database, "invoices"));
            boolean keyConflict = false;
            try {
                new SaleService(database).postSale(
                        "cash-sale-item", 1, false, null, cashKey);
            } catch (IllegalStateException expected) {
                keyConflict = true;
            }
            assertTrue(keyConflict);
            assertEquals(2L, database.inventoryDao().getItem("cash-sale-item").quantity);
            assertEquals(1, countRows(database, "invoices"));

            insertInventoryItem(database, "credit-sale-item", 3, 25, 60);
            Invoice creditInvoice = new SaleService(database).postSale(
                    "credit-sale-item", 1, true, "عميل اختبار", "credit-sale-once");
            assertEquals("SALE_CREDIT", creditInvoice.type);
            assertEquals(0L, creditInvoice.paid);
            assertNotNull(database.erpDao().getPartner(creditInvoice.partnerId));
            assertEquals(2, countRows(database, "invoices"));
            assertEquals(1, countRows(database, "payments"));
            assertEquals(1, countRows(database, "cash_movements"));
            assertBalancedJournal(database, creditInvoice.journalEntryId);
        } finally {
            database.close();
        }
    }

    @Test
    public void saleReturnRestocksOnceRefundsCashAndRejectsExcessQuantity() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            insertInventoryItem(database, "sale-return-item", 4, 50, 100);
            Invoice sale = new SaleService(database).postSale(
                    "sale-return-item", 2, false, null, "sale-return-source");
            InvoiceLine soldLine = database.erpDao().getInvoiceLines(sale.invoiceId).get(0);

            ReturnService service = new ReturnService(database);
            ReturnService.ReturnLine line =
                    new ReturnService.ReturnLine(soldLine.lineId, 1, true);
            Invoice returned = service.returnSale(
                    sale.invoiceId, Collections.singletonList(line), "sale-return-once");

            assertEquals("SALE_RETURN", returned.type);
            assertEquals(sale.invoiceId, returned.originalInvoiceId);
            assertEquals(100L, returned.total);
            assertEquals(3L, database.inventoryDao().getItem("sale-return-item").quantity);
            assertEquals(3_000_000L,
                    database.inventoryDao().getItem("sale-return-item").quantityScaled);
            InvoiceLine returnedScaledLine =
                    database.erpDao().getInvoiceLines(returned.invoiceId).get(0);
            assertEquals(1_000_000L, returnedScaledLine.baseQuantityScaled);
            assertEquals(1_000_000L, database.inventoryDao()
                    .getMovementByReference(returned.invoiceId, "SALE_RETURN").quantityChangeScaled);
            assertEquals(50L, database.inventoryDao()
                    .getItem("sale-return-item").purchasePriceAverage);
            assertEquals(100L, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertBalancedJournal(database, returned.journalEntryId);
            assertEquals(returned.invoiceId, service.returnSale(
                    sale.invoiceId, Collections.singletonList(line), "sale-return-once")
                    .invoiceId);

            boolean excessRejected = false;
            try {
                service.returnSale(sale.invoiceId, Collections.singletonList(
                        new ReturnService.ReturnLine(soldLine.lineId, 2, true)),
                        "sale-return-excess");
            } catch (IllegalArgumentException expected) {
                excessRejected = true;
            }
            assertTrue(excessRejected);
            assertEquals(3L, database.inventoryDao().getItem("sale-return-item").quantity);
            assertEquals(2, countRows(database, "invoices"));
        } finally {
            database.close();
        }
    }

    @Test
    public void purchaseReturnReducesStockAndSupplierBalanceWithBalancedJournal() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            insertInventoryItem(database, "purchase-return-item", 0, 0, 100);
            BusinessPartner supplier = new BusinessPartner();
            supplier.partnerId = "purchase-return-supplier";
            supplier.name = "Purchase return supplier";
            supplier.type = BusinessPartner.TYPE_SUPPLIER;
            supplier.createdAt = System.currentTimeMillis();
            database.erpDao().insertPartner(supplier);

            Invoice purchase = new PurchaseService(database).postPurchase(
                    supplier.partnerId,
                    Collections.singletonList(new PurchaseService.PurchaseLine(
                            "purchase-return-item", 2, 50)),
                    20, 0, MoneyCurrency.YER, "purchase-return-source");
            InvoiceLine purchasedLine = database.erpDao()
                    .getInvoiceLines(purchase.invoiceId).get(0);
            assertEquals(2_000_000L, purchasedLine.enteredQuantityScaled);
            assertEquals(2_000_000L, purchasedLine.baseQuantityScaled);
            assertEquals(2_000_000L, database.inventoryDao()
                    .getItem("purchase-return-item").quantityScaled);
            assertEquals(2_000_000L, database.inventoryDao()
                    .getMovementByReference(purchase.invoiceId, "PURCHASE").quantityChangeScaled);

            Invoice returned = new ReturnService(database).returnPurchase(
                    purchase.invoiceId,
                    Collections.singletonList(new ReturnService.ReturnLine(
                            purchasedLine.lineId, 1, false)),
                    "purchase-return-once");

            assertEquals("PURCHASE_RETURN", returned.type);
            assertEquals(60L, returned.total);
            assertEquals(1L, database.inventoryDao()
                    .getItem("purchase-return-item").quantity);
            assertEquals(1_000_000L, database.inventoryDao()
                    .getItem("purchase-return-item").quantityScaled);
            assertEquals(-1_000_000L, database.inventoryDao()
                    .getMovementByReference(returned.invoiceId, "PURCHASE_RETURN")
                    .quantityChangeScaled);
            assertEquals(60L, database.inventoryDao()
                    .getItem("purchase-return-item").purchasePriceAverage);
            assertEquals(60L, database.erpDao().getInvoice(purchase.invoiceId).returnedAmount);
            assertBalancedJournal(database, returned.journalEntryId);
        } finally {
            database.close();
        }
    }

    @Test
    public void purchasePaymentsAndCreditReceiptsUpdateBalancesExactlyOnce() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            new CashOpeningService(database).postOpeningCash(
                    1_000, MoneyCurrency.YER, "service-opening-cash");
            insertInventoryItem(database, "purchase-payment-item", 0, 0, 100);
            BusinessPartner supplier = new BusinessPartner();
            supplier.partnerId = "payment-service-supplier";
            supplier.name = "Payment service supplier";
            supplier.type = BusinessPartner.TYPE_SUPPLIER;
            supplier.createdAt = System.currentTimeMillis();
            database.erpDao().insertPartner(supplier);

            Invoice purchase = new PurchaseService(database).postPurchase(
                    supplier.partnerId,
                    Collections.singletonList(new PurchaseService.PurchaseLine(
                            "purchase-payment-item", 2, 50)),
                    20, 30, MoneyCurrency.YER, "purchase-payment-source");
            assertEquals(120L, purchase.total);
            assertEquals(970L, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertEquals(60L, database.inventoryDao()
                    .getItem("purchase-payment-item").purchasePriceAverage);
            assertBalancedJournal(database, purchase.journalEntryId);

            CashBox paymentCashBox = AccountingAccounts.cashBox(
                    database, MoneyCurrency.YER, System.currentTimeMillis());
            WorkShift paymentShift = new WorkShiftService(database).openShift(
                    paymentCashBox.cashBoxId, database.erpDao().getCashBoxBalance(paymentCashBox.cashBoxId));

            PaymentService paymentServiceForPreview = new PaymentService(database);
            assertEquals(40L, paymentServiceForPreview.previewPartnerBalanceAfterInvoicePayment(
                    purchase.invoiceId, 50));
            Payment supplierPayment = paymentServiceForPreview.postSupplierPayment(
                    purchase.invoiceId, 50, "supplier-payment-once");
            assertEquals(supplierPayment.paymentId,
                    new PaymentService(database).postSupplierPayment(
                            purchase.invoiceId, 50, "supplier-payment-once").paymentId);
            assertEquals(80L, database.erpDao().getInvoice(purchase.invoiceId).paid);
            assertEquals(920L, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertEquals(paymentShift.shiftId,
                    database.accountDao().getJournalEntry(supplierPayment.journalEntryId).shiftId);
            assertEquals(paymentShift.shiftId, database.erpDao().getCashMovementByReference(
                    "SUPPLIER_PAYMENT", supplierPayment.paymentId).shiftId);
            assertBalancedJournal(database, supplierPayment.journalEntryId);

            Invoice creditSale = new SaleService(database).postSale(
                    "purchase-payment-item", 1, true, "عميل التحصيل", "credit-payment-source");
            assertEquals(75L, paymentServiceForPreview.previewPartnerBalanceAfterInvoicePayment(
                    creditSale.invoiceId, 25));
            Payment receipt = paymentServiceForPreview.postCustomerReceipt(
                    creditSale.invoiceId, 25, "customer-receipt-once");
            assertEquals(25L, database.erpDao().getInvoice(creditSale.invoiceId).paid);
            assertEquals(945L, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertEquals(paymentShift.shiftId,
                    database.accountDao().getJournalEntry(receipt.journalEntryId).shiftId);
            assertEquals(paymentShift.shiftId, database.erpDao().getCashMovementByReference(
                    "RECEIPT", receipt.paymentId).shiftId);
            assertBalancedJournal(database, receipt.journalEntryId);

            PaymentService paymentService = new PaymentService(database);
            Payment reversedSupplierPayment = paymentService.reversePayment(
                    supplierPayment.paymentId, "تصحيح سند سداد المورد");
            assertEquals("REVERSAL_OUT", reversedSupplierPayment.direction);
            assertEquals(30L, database.erpDao().getInvoice(purchase.invoiceId).paid);
            assertEquals(995L, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertEquals(paymentShift.shiftId,
                    database.accountDao().getJournalEntry(reversedSupplierPayment.journalEntryId).shiftId);
            assertEquals(paymentShift.shiftId, database.erpDao().getCashMovementByReference(
                    "PAYMENT_REVERSAL", reversedSupplierPayment.paymentId).shiftId);
            assertBalancedJournal(database, reversedSupplierPayment.journalEntryId);
            assertEquals(reversedSupplierPayment.paymentId,
                    paymentService.reversePayment(supplierPayment.paymentId,
                            "إعادة الطلب نفسه").paymentId);

            Payment reversedReceipt = paymentService.reversePayment(
                    receipt.paymentId, "تصحيح سند قبض العميل");
            assertEquals("REVERSAL_IN", reversedReceipt.direction);
            assertEquals(0L, database.erpDao().getInvoice(creditSale.invoiceId).paid);
            assertEquals("UNPAID", database.erpDao().getInvoice(creditSale.invoiceId).paymentStatus);
            assertEquals(970L, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertEquals(paymentShift.shiftId,
                    database.accountDao().getJournalEntry(reversedReceipt.journalEntryId).shiftId);
            assertEquals(paymentShift.shiftId, database.erpDao().getCashMovementByReference(
                    "PAYMENT_REVERSAL", reversedReceipt.paymentId).shiftId);
            assertBalancedJournal(database, reversedReceipt.journalEntryId);
        } finally {
            database.close();
        }
    }

    @Test
    public void customerFullSettlementDiscountPostsAndReversesAtomically() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            insertInventoryItem(database, "settlement-discount-item", 2, 40, 100);
            Invoice sale = new SaleService(database).postSale(
                    "settlement-discount-item", 1, true, "عميل تسوية الخصم",
                    "settlement-discount-sale");
            PaymentService service = new PaymentService(database);
            service.setSettlementDiscountEnabled(true);
            int auditEventsBeforeReceipt = countRows(database, "audit_events");
            assertEquals(2L, service.previewCustomerSettlementDiscount(sale.invoiceId, 98));
            assertEquals(0L, service.previewCustomerSettlementDiscount(sale.invoiceId, 97));
            assertEquals(0L, service.previewCustomerSettlementDiscount(sale.invoiceId, 100));

            Payment receipt = service.postCustomerReceipt(
                    sale.invoiceId, 98, "settlement-discount-receipt");
            assertEquals(2L, receipt.discount);
            assertEquals(98L, receipt.amount);
            assertEquals(100L, database.erpDao().getInvoice(sale.invoiceId).paid);
            assertEquals("PAID", database.erpDao().getInvoice(sale.invoiceId).paymentStatus);
            assertEquals(98L, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertBalancedJournal(database, receipt.journalEntryId);
            assertEquals(1, countRows(database, "payments"));
            assertEquals(auditEventsBeforeReceipt + 1, countRows(database, "audit_events"));

            Payment reversal = service.reversePayment(
                    receipt.paymentId, "اختبار عكس خصم التسوية");
            assertEquals(2L, reversal.discount);
            assertEquals(0L, database.erpDao().getInvoice(sale.invoiceId).paid);
            assertEquals("UNPAID", database.erpDao().getInvoice(sale.invoiceId).paymentStatus);
            assertEquals(0L, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertBalancedJournal(database, reversal.journalEntryId);
            assertEquals(auditEventsBeforeReceipt + 2, countRows(database, "audit_events"));
        } finally {
            database.close();
        }
    }

    @Test
    public void cashTenderCalculatesChangeAndPostsSeparateAtomicCashMovements() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            new CashOpeningService(database).postOpeningCash(
                    100, MoneyCurrency.YER, "cash-tender-opening");
            CashBox cashBox = AccountingAccounts.cashBox(
                    database, MoneyCurrency.YER, System.currentTimeMillis());
            WorkShift shift = new WorkShiftService(database).openShift(cashBox.cashBoxId, 100);
            insertInventoryItem(database, "cash-tender-item", 5, 10, 50);

            Invoice sale = new SaleService(database).postSaleWithCashTender(
                    Collections.singletonList(new SaleService.SaleLine("cash-tender-item", 1)),
                    70, MoneyCurrency.YER, "cash-tender-sale");

            assertEquals(50L, sale.total);
            assertEquals(50L, sale.paid);
            assertEquals(150L, database.erpDao().getCashBalance(MoneyCurrency.YER));
            CashMovement tender = database.erpDao().getCashMovementByReference(
                    "SALE_TENDER", sale.invoiceId);
            CashMovement change = database.erpDao().getCashMovementByReference(
                    "SALE_CHANGE", sale.invoiceId);
            assertNotNull(tender);
            assertNotNull(change);
            assertEquals(70L, tender.amount);
            assertEquals(-20L, change.amount);
            assertEquals(shift.shiftId,
                    database.accountDao().getJournalEntry(sale.journalEntryId).shiftId);
            assertEquals(shift.shiftId, tender.shiftId);
            assertEquals(shift.shiftId, change.shiftId);
            assertEquals(0L, tender.amount + change.amount - sale.total);
            assertEquals(0, database.accountDao().countUnbalancedPostedJournalEntries());
            assertEquals(4_000_000L, database.inventoryDao().getItem("cash-tender-item").quantityScaled);
        } finally {
            database.close();
        }
    }

    @Test
    public void insufficientCashDrawerForChangeRollsBackEntireSale() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            new CashOpeningService(database).postOpeningCash(
                    10, MoneyCurrency.YER, "cash-change-insufficient-opening");
            insertInventoryItem(database, "cash-change-insufficient-item", 2, 10, 50);
            boolean rejected = false;
            try {
                new SaleService(database).postSaleWithCashTender(
                        Collections.singletonList(new SaleService.SaleLine(
                                "cash-change-insufficient-item", 1)),
                        70, MoneyCurrency.YER, "cash-change-insufficient-sale");
            } catch (IllegalStateException expected) {
                rejected = expected.getMessage().contains("رصيد الصندوق غير كافٍ");
            }
            assertTrue(rejected);
            assertEquals(2_000_000L, database.inventoryDao()
                    .getItem("cash-change-insufficient-item").quantityScaled);
            assertEquals(0, countRows(database, "invoices"));
            assertEquals(1, countRows(database, "journal_entries"));
            assertEquals(1, countRows(database, "cash_movements"));
            assertEquals(10L, database.erpDao().getCashBalance(MoneyCurrency.YER));
        } finally {
            database.close();
        }
    }

    @Test
    public void fractionalConvertedSaleUsesAdditionalBarcodeAndSnapshotsConversion() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            Unit piece = new Unit();
            piece.unitId = "fraction-piece";
            piece.unitName = "حبة";
            database.inventoryDao().insertUnitIfMissing(piece);
            Unit carton = new Unit();
            carton.unitId = "fraction-carton";
            carton.unitName = "كرتون";
            database.inventoryDao().insertUnitIfMissing(carton);

            InventoryItem item = new InventoryItem();
            item.itemId = "fraction-converted-item";
            item.itemName = "صنف كسري";
            item.barcode = "fraction-main-barcode";
            item.baseUnitId = piece.unitId;
            item.quantityScaled = 750_000L;
            item.quantity = 0;
            item.purchasePriceAverage = 100;
            item.sellingPrice = 200;
            item.currencyCode = MoneyCurrency.YER;
            database.inventoryDao().insertItem(item);
            new InventoryCatalogService(database).addBarcode(item.itemId, "fraction-extra-barcode");
            new InventoryCatalogService(database).createUnitConversion(
                    item.itemId, carton.unitId, 2_000_000L, "كرتون يحتوي حبتين");

            assertEquals(item.itemId, database.inventoryDao()
                    .getItemByBarcode("fraction-extra-barcode").itemId);
            SaleService service = new SaleService(database);
            SaleService.SaleLine valid = new SaleService.SaleLine(item.itemId,
                    new java.math.BigDecimal("0.25"), carton.unitId);
            assertEquals(100L, service.previewSaleTotal(
                    Collections.singletonList(valid), MoneyCurrency.YER));
            Invoice sale = service.postSaleFullyPaid(
                    Collections.singletonList(valid), MoneyCurrency.YER,
                    "fraction-converted-sale");
            InvoiceLine postedLine = database.erpDao().getInvoiceLines(sale.invoiceId).get(0);
            assertEquals(250_000L, postedLine.enteredQuantityScaled);
            assertEquals(2_000_000L, postedLine.conversionFactorScaled);
            assertEquals(500_000L, postedLine.baseQuantityScaled);
            assertEquals(250_000L, database.inventoryDao()
                    .getItem(item.itemId).quantityScaled);

            boolean insufficientRejected = false;
            try {
                service.previewSaleTotal(Collections.singletonList(
                        new SaleService.SaleLine(item.itemId,
                                new java.math.BigDecimal("0.5"), carton.unitId)),
                        MoneyCurrency.YER);
            } catch (IllegalStateException expected) {
                insufficientRejected = true;
            }
            assertTrue(insufficientRejected);
        } finally {
            database.close();
        }
    }

    @Test
    public void fullyPaidCashSalesCanLinkCustomerWithoutCreatingNewReceivable() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            BusinessPartner customer = createPartner(database,
                    "cash-sale-linked-customer", BusinessPartner.TYPE_CUSTOMER);
            new OpeningBalanceService(database).postPartnerBalance(
                    customer.partnerId, OpeningBalanceService.CUSTOMER_RECEIVABLE,
                    750, MoneyCurrency.YER, "cash-sale-linked-opening");
            insertInventoryItem(database, "cash-sale-linked-item", 10, 20, 100);

            SaleService service = new SaleService(database);
            Invoice fullyPaid = service.postSaleFullyPaid(
                    Collections.singletonList(new SaleService.SaleLine(
                            "cash-sale-linked-item", 1)),
                    customer.name, MoneyCurrency.YER, "cash-sale-linked-full");
            assertEquals(customer.partnerId, fullyPaid.partnerId);
            assertEquals("SALE_CASH", fullyPaid.type);
            assertPartnerSaleHasNoReceivableLine(database, fullyPaid, customer.partnerId);
            PartnerBalanceSnapshot first = new PartnerBalanceService(database)
                    .getSnapshotAtEntry(customer.partnerId, fullyPaid.journalEntryId);
            assertEquals(Long.valueOf(750L), first.previous.get(MoneyCurrency.YER));
            assertEquals(Long.valueOf(750L), first.current.get(MoneyCurrency.YER));

            Invoice cashTender = service.postSaleWithCashTender(
                    Collections.singletonList(new SaleService.SaleLine(
                            "cash-sale-linked-item", 1)),
                    100, customer.name, MoneyCurrency.YER, "cash-sale-linked-tender");
            assertEquals(customer.partnerId, cashTender.partnerId);
            assertPartnerSaleHasNoReceivableLine(database, cashTender, customer.partnerId);
            PartnerBalanceSnapshot second = new PartnerBalanceService(database)
                    .getSnapshotAtEntry(customer.partnerId, cashTender.journalEntryId);
            assertEquals(Long.valueOf(750L), second.previous.get(MoneyCurrency.YER));
            assertEquals(Long.valueOf(750L), second.current.get(MoneyCurrency.YER));
            assertBalancedJournal(database, fullyPaid.journalEntryId);
            assertBalancedJournal(database, cashTender.journalEntryId);
        } finally {
            database.close();
        }
    }

    private static void assertPartnerSaleHasNoReceivableLine(
            AppDatabase database, Invoice invoice, String partnerId) {
        try (Cursor cursor = database.getOpenHelper().getReadableDatabase().query(
                "SELECT COUNT(*) FROM journal_lines WHERE entryId = ? AND partnerId = ?",
                new String[]{invoice.journalEntryId, partnerId})) {
            assertTrue(cursor.moveToFirst());
            assertEquals(0L, cursor.getLong(0));
        }
    }

    @Test
    public void receiptAndSupplierPaymentSnapshotsShowBalancesBeforeAndAfterVoucher() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            new CashOpeningService(database).postOpeningCash(
                    2_000, MoneyCurrency.YER, "voucher-snapshot-opening-cash");

            BusinessPartner customer = createPartner(database,
                    "voucher-snapshot-customer", BusinessPartner.TYPE_CUSTOMER);
            insertInventoryItem(database, "voucher-snapshot-sale-item", 5, 20, 100);
            Invoice sale = new SaleService(database).postSale(
                    Collections.singletonList(new SaleService.SaleLine(
                            "voucher-snapshot-sale-item", 2)),
                    0, customer.name, MoneyCurrency.YER, "voucher-snapshot-sale");
            PartnerBalanceSnapshot saleSnapshot = new PartnerBalanceService(database)
                    .getSnapshotAtEntry(customer.partnerId, sale.journalEntryId);
            assertEquals(Long.valueOf(0L), saleSnapshot.previous.get(MoneyCurrency.YER));
            assertEquals(Long.valueOf(200L), saleSnapshot.current.get(MoneyCurrency.YER));

            Payment receipt = new PaymentService(database).postCustomerReceipt(
                    sale.invoiceId, 50, "voucher-snapshot-receipt");
            PartnerBalanceSnapshot receiptSnapshot = new PartnerBalanceService(database)
                    .getSnapshotAtEntry(customer.partnerId, receipt.journalEntryId);
            assertEquals(Long.valueOf(200L), receiptSnapshot.previous.get(MoneyCurrency.YER));
            assertEquals(Long.valueOf(150L), receiptSnapshot.current.get(MoneyCurrency.YER));

            BusinessPartner supplier = createPartner(database,
                    "voucher-snapshot-supplier", BusinessPartner.TYPE_SUPPLIER);
            insertInventoryItem(database, "voucher-snapshot-purchase-item", 0, 0, 100);
            Invoice purchase = new PurchaseService(database).postPurchase(
                    supplier.partnerId,
                    Collections.singletonList(new PurchaseService.PurchaseLine(
                            "voucher-snapshot-purchase-item", 2, 100)),
                    0, 0, MoneyCurrency.YER, "voucher-snapshot-purchase");
            PartnerBalanceSnapshot purchaseSnapshot = new PartnerBalanceService(database)
                    .getSnapshotAtEntry(supplier.partnerId, purchase.journalEntryId);
            assertEquals(Long.valueOf(0L), purchaseSnapshot.previous.get(MoneyCurrency.YER));
            assertEquals(Long.valueOf(200L), purchaseSnapshot.current.get(MoneyCurrency.YER));

            Payment supplierPayment = new PaymentService(database).postSupplierPayment(
                    purchase.invoiceId, 50, "voucher-snapshot-supplier-payment");
            PartnerBalanceSnapshot paymentSnapshot = new PartnerBalanceService(database)
                    .getSnapshotAtEntry(supplier.partnerId, supplierPayment.journalEntryId);
            assertEquals(Long.valueOf(200L), paymentSnapshot.previous.get(MoneyCurrency.YER));
            assertEquals(Long.valueOf(150L), paymentSnapshot.current.get(MoneyCurrency.YER));
            assertBalancedJournal(database, receipt.journalEntryId);
            assertBalancedJournal(database, supplierPayment.journalEntryId);
        } finally {
            database.close();
        }
    }

    @Test
    public void unitConversionHistoryIsAppendOnlyAndRollsBackWithFailedUpdate() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            Unit base = new Unit();
            base.unitId = "history-base-unit";
            base.unitName = "حبة";
            database.inventoryDao().insertUnitIfMissing(base);
            Unit carton = new Unit();
            carton.unitId = "history-carton-unit";
            carton.unitName = "كرتون";
            database.inventoryDao().insertUnitIfMissing(carton);
            InventoryItem item = new InventoryItem();
            item.itemId = "history-conversion-item";
            item.itemName = "صنف تاريخ التحويل";
            item.baseUnitId = base.unitId;
            item.sellingPrice = 100;
            item.currencyCode = MoneyCurrency.YER;
            database.inventoryDao().insertItem(item);

            InventoryCatalogService service = new InventoryCatalogService(database);
            service.createUnitConversion(item.itemId, carton.unitId,
                    2_000_000L, "إنشاء التحويل");
            UnitConversion conversion = database.inventoryDao()
                    .getUnitConversionForManagement(item.itemId, carton.unitId);
            service.updateUnitConversion(item.itemId, carton.unitId,
                    3_000_000L, true, "تغيير محتوى الكرتون");
            List<AppSetting> history = service.getUnitConversionHistory(conversion.conversionId);
            assertEquals(1, history.size());
            assertTrue(history.get(0).settingValue.startsWith("2000000|3000000|"));

            database.getOpenHelper().getWritableDatabase().execSQL(
                    "CREATE TRIGGER reject_conversion_update BEFORE UPDATE ON unit_conversions "
                            + "WHEN OLD.itemId = 'history-conversion-item' "
                            + "BEGIN SELECT RAISE(IGNORE); END");
            boolean failed = false;
            try {
                service.updateUnitConversion(item.itemId, carton.unitId,
                        4_000_000L, true, "تغيير يجب أن يفشل");
            } catch (IllegalStateException expected) {
                failed = true;
            }
            assertTrue(failed);
            assertEquals(3_000_000L, database.inventoryDao()
                    .getUnitConversionForManagement(item.itemId, carton.unitId)
                    .baseUnitsPerUnitScaled);
            assertEquals(1, service.getUnitConversionHistory(conversion.conversionId).size());
        } finally {
            database.close();
        }
    }

    @Test
    public void partnerBalancesAndPreviewsArePostedOnlyAndCurrencySeparated() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            BusinessPartner customer = createPartner(database,
                    "partner-balance-customer", BusinessPartner.TYPE_CUSTOMER);
            BusinessPartner supplier = createPartner(database,
                    "partner-balance-supplier", BusinessPartner.TYPE_SUPPLIER);
            String customerYer = AccountingAccounts.account(database, "system-receivables",
                    "ذمم العملاء", "ASSET", MoneyCurrency.YER);
            String customerSar = AccountingAccounts.account(database, "system-receivables",
                    "ذمم العملاء", "ASSET", MoneyCurrency.SAR);
            String supplierYer = AccountingAccounts.account(database, "system-payables",
                    "ذمم الموردين", "LIABILITY", MoneyCurrency.YER);
            String sales = AccountingAccounts.account(database, "partner-balance-sales",
                    "مبيعات اختبار", "INCOME", MoneyCurrency.YER);
            String salesSar = AccountingAccounts.account(database, "partner-balance-sales",
                    "مبيعات اختبار", "INCOME", MoneyCurrency.SAR);
            database.runInTransaction(() -> {
                JournalEntry customerYerEntry = AccountingAccounts.newEntry(database,
                        "رصيد عميل بالريال اليمني", "BALANCE_TEST", "customer-balance-yer", 100);
                AccountingEngine.postLines(database, customerYerEntry, Arrays.asList(
                        AccountingAccounts.line(customerYerEntry.entryId, customerYer,
                                customer.partnerId, 100, 0),
                        AccountingAccounts.line(customerYerEntry.entryId, sales, null, 0, 100)));
                JournalEntry customerSarEntry = AccountingAccounts.newEntry(database,
                        "رصيد عميل بالريال السعودي", "BALANCE_TEST", "customer-balance-sar", 25);
                AccountingEngine.postLines(database, customerSarEntry, Arrays.asList(
                        AccountingAccounts.line(customerSarEntry.entryId, customerSar,
                                customer.partnerId, 25, 0),
                        AccountingAccounts.line(customerSarEntry.entryId, salesSar, null, 0, 25)));
                JournalEntry supplierEntry = AccountingAccounts.newEntry(database,
                        "رصيد مورد اختباري", "BALANCE_TEST", "supplier-balance", 150);
                AccountingEngine.postLines(database, supplierEntry, Arrays.asList(
                        AccountingAccounts.line(supplierEntry.entryId, sales, null, 150, 0),
                        AccountingAccounts.line(supplierEntry.entryId, supplierYer,
                                supplier.partnerId, 0, 150)));
                JournalEntry unposted = new JournalEntry();
                unposted.entryId = "partner-balance-unposted";
                unposted.date = AppDateTime.formatUtc(System.currentTimeMillis());
                unposted.description = "حركة غير مرحلة يجب استبعادها";
                unposted.referenceType = "BALANCE_DRAFT";
                unposted.referenceId = "balance-draft";
                unposted.totalDebit = 500;
                unposted.totalCredit = 500;
                unposted.isPosted = false;
                database.accountDao().insertJournalEntry(unposted);
                database.accountDao().insertJournalLines(Collections.singletonList(
                        AccountingAccounts.line(unposted.entryId, customerYer,
                                customer.partnerId, 500, 0)));
            });

            PartnerBalanceService service = new PartnerBalanceService(database);
            java.util.Map<String, Long> customerBalances =
                    service.getPostedBalances(customer.partnerId);
            java.util.Map<String, Long> supplierBalances =
                    service.getPostedBalances(supplier.partnerId);
            assertEquals(Long.valueOf(100), customerBalances.get(MoneyCurrency.YER));
            assertEquals(Long.valueOf(25), customerBalances.get(MoneyCurrency.SAR));
            assertEquals(Long.valueOf(150), supplierBalances.get(MoneyCurrency.YER));
            assertEquals(140L, service.previewAfter(customer.partnerId,
                    MoneyCurrency.YER, 40, 0));
            assertEquals(120L, service.previewAfter(supplier.partnerId,
                    MoneyCurrency.YER, 30, 0));
            assertEquals("عليه (مدين)", PartnerBalanceService.balanceLabel(
                    BusinessPartner.TYPE_CUSTOMER, 100));
            assertEquals("له (دائن)", PartnerBalanceService.balanceLabel(
                    BusinessPartner.TYPE_SUPPLIER, 100));
        } finally {
            database.close();
        }
    }

    @Test
    public void multiItemPartialSaleUpdatesEachStockCashCustomerAndJournalOnce() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            insertInventoryItem(database, "multi-sale-first", 5, 20, 50);
            insertInventoryItem(database, "multi-sale-second", 4, 40, 100);
            List<SaleService.SaleLine> lines = Arrays.asList(
                    new SaleService.SaleLine("multi-sale-first", 2),
                    new SaleService.SaleLine("multi-sale-second", 1));

            SaleService service = new SaleService(database);
            Invoice sale = service.postSale(lines, 70, "عميل بيع جزئي",
                    MoneyCurrency.YER, "multi-sale-partial");

            assertEquals("SALE_CREDIT", sale.type);
            assertEquals("PARTIAL", sale.paymentStatus);
            assertEquals(200L, sale.total);
            assertEquals(70L, sale.paid);
            assertNotNull(database.erpDao().getPartner(sale.partnerId));
            assertEquals(3L, database.inventoryDao().getItem("multi-sale-first").quantity);
            assertEquals(3L, database.inventoryDao().getItem("multi-sale-second").quantity);
            assertEquals(2, database.erpDao().getInvoiceLines(sale.invoiceId).size());
            assertEquals(70L, database.erpDao().getCashBalance(MoneyCurrency.YER));
            boolean cashDebitPosted = false;
            for (AccountLedgerRow row : database.accountDao().getPostedAccountLedger("system-cash")) {
                if (sale.invoiceId.equals(row.referenceId)) {
                    assertEquals(70L, row.debit);
                    cashDebitPosted = true;
                }
            }
            boolean customerReceivablePosted = false;
            for (AccountLedgerRow row : database.accountDao()
                    .getPostedAccountLedger("system-receivables")) {
                if (sale.invoiceId.equals(row.referenceId)) {
                    assertEquals(130L, row.debit);
                    customerReceivablePosted = true;
                }
            }
            assertTrue("المدفوع يجب أن يرحل للصندوق", cashDebitPosted);
            assertTrue("المتبقي يجب أن يرحل على العميل", customerReceivablePosted);
            assertEquals(1, countRows(database, "payments"));
            assertBalancedJournal(database, sale.journalEntryId);

            Invoice repeated = service.postSale(lines, 70, "عميل بيع جزئي",
                    MoneyCurrency.YER, "multi-sale-partial");
            assertEquals(sale.invoiceId, repeated.invoiceId);
            assertEquals(3L, database.inventoryDao().getItem("multi-sale-first").quantity);
            assertEquals(1, countRows(database, "invoices"));
            assertEquals(1, countRows(database, "payments"));
        } finally {
            database.close();
        }
    }

    @Test
    public void openingBalancesAndNewItemsPostBalancedEntriesAndSettleNormally() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            new CashOpeningService(database).postOpeningCash(
                    300, MoneyCurrency.YER, "opening-full-cash");

            InventoryItem item = new InventoryItem();
            item.itemId = "opening-created-item";
            item.itemName = "Opening created item";
            item.sellingPrice = 80;
            new InventoryService(database).createItem(
                    item, 3, 20, "opening-created-item-once");
            assertEquals(3L, database.inventoryDao().getItem(item.itemId).quantity);
            assertEquals(3_000_000L,
                    database.inventoryDao().getItem(item.itemId).quantityScaled);
            assertEquals(3_000_000L, database.inventoryDao()
                    .getMovementByReference("opening-created-item-once", "OPENING_STOCK")
                    .quantityChangeScaled);
            assertEquals(20L, database.inventoryDao().getItem(item.itemId).purchasePriceAverage);
            new InventoryService(database).createItem(
                    item, 3, 20, "opening-created-item-once");
            assertEquals(1, countRows(database, "inventory_items"));
            assertEquals(1, countRows(database, "stock_movements"));

            BusinessPartner customer = createPartner(database,
                    "opening-customer", BusinessPartner.TYPE_CUSTOMER);
            BusinessPartner supplier = createPartner(database,
                    "opening-supplier", BusinessPartner.TYPE_SUPPLIER);
            OpeningBalanceService openingBalances = new OpeningBalanceService(database);
            Invoice receivable = openingBalances.postPartnerBalance(customer.partnerId,
                    OpeningBalanceService.CUSTOMER_RECEIVABLE, 150,
                    MoneyCurrency.YER, "opening-customer-balance");
            Invoice payable = openingBalances.postPartnerBalance(supplier.partnerId,
                    OpeningBalanceService.SUPPLIER_PAYABLE, 200,
                    MoneyCurrency.YER, "opening-supplier-balance");
            assertEquals(1, database.erpDao().getOutstandingInvoicesByTypes(
                    Collections.singletonList(OpeningBalanceService.CUSTOMER_RECEIVABLE)).size());
            assertEquals(1, database.erpDao().getOutstandingInvoicesByTypes(
                    Collections.singletonList(OpeningBalanceService.SUPPLIER_PAYABLE)).size());
            assertBalancedJournal(database, receivable.journalEntryId);
            assertBalancedJournal(database, payable.journalEntryId);

            Payment receipt = new PaymentService(database).postCustomerReceipt(
                    receivable.invoiceId, 50, "opening-customer-receipt");
            Payment payment = new PaymentService(database).postSupplierPayment(
                    payable.invoiceId, 80, "opening-supplier-payment");
            assertEquals(100L, database.erpDao().getInvoice(receivable.invoiceId).total
                    - database.erpDao().getInvoice(receivable.invoiceId).paid);
            assertEquals(120L, database.erpDao().getInvoice(payable.invoiceId).total
                    - database.erpDao().getInvoice(payable.invoiceId).paid);
            assertEquals(270L, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertBalancedJournal(database, receipt.journalEntryId);
            assertBalancedJournal(database, payment.journalEntryId);
        } finally {
            database.close();
        }
    }

    @Test
    public void supplierCreditPurchaseDoesNotRequireOpeningCash() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            insertInventoryItem(database, "credit-only-purchase-item", 0, 0, 100);
            BusinessPartner supplier = createPartner(database,
                    "credit-only-supplier", BusinessPartner.TYPE_SUPPLIER);

            Invoice purchase = new PurchaseService(database).postPurchase(
                    supplier.partnerId,
                    Collections.singletonList(new PurchaseService.PurchaseLine(
                            "credit-only-purchase-item", 4, 25)),
                    0, 0, MoneyCurrency.YER, "credit-only-purchase");

            assertEquals(0L, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertEquals("UNPAID", purchase.paymentStatus);
            assertEquals(4L, database.inventoryDao()
                    .getItem("credit-only-purchase-item").quantity);
            assertBalancedJournal(database, purchase.journalEntryId);
        } finally {
            database.close();
        }
    }

    @Test
    public void sevenAccountingServicesAttachTheirCashOperationsToTheActiveShift() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            new CashOpeningService(database).postOpeningCash(
                    10_000, MoneyCurrency.YER, "shift-services-opening-cash");
            CashBox cashBox = AccountingAccounts.cashBox(
                    database, MoneyCurrency.YER, System.currentTimeMillis());
            WorkShift shift = new WorkShiftService(database).openShift(
                    cashBox.cashBoxId, 10_000);

            insertInventoryItem(database, "shift-sale-item", 2, 10, 100);
            Invoice sale = new SaleService(database).postSaleFullyPaid(
                    Collections.singletonList(new SaleService.SaleLine("shift-sale-item", 1)),
                    MoneyCurrency.YER, "shift-services-sale");
            assertEquals(shift.shiftId,
                    database.accountDao().getJournalEntry(sale.journalEntryId).shiftId);

            insertInventoryItem(database, "shift-purchase-item", 0, 0, 100);
            BusinessPartner supplier = createPartner(
                    database, "shift-services-supplier", BusinessPartner.TYPE_SUPPLIER);
            Invoice purchase = new PurchaseService(database).postPurchase(
                    supplier.partnerId,
                    Collections.singletonList(new PurchaseService.PurchaseLine(
                            "shift-purchase-item", 2, 50)),
                    0, 0, MoneyCurrency.YER, "shift-services-purchase");
            assertNull(database.accountDao().getJournalEntry(purchase.journalEntryId).shiftId);

            Payment payment = new PaymentService(database).postSupplierPayment(
                    purchase.invoiceId, 50, "shift-services-payment");
            assertEquals(shift.shiftId,
                    database.accountDao().getJournalEntry(payment.journalEntryId).shiftId);

            InvoiceLine saleLine = database.erpDao().getInvoiceLines(sale.invoiceId).get(0);
            Invoice returned = new ReturnService(database).returnSale(
                    sale.invoiceId,
                    Collections.singletonList(new ReturnService.ReturnLine(
                            saleLine.lineId, 1, true)),
                    "shift-services-return");
            assertEquals(shift.shiftId,
                    database.accountDao().getJournalEntry(returned.journalEntryId).shiftId);

            Invoice reversal = new ReturnReversalService(database).reverse(
                    returned.invoiceId, "اختبار ربط الوردية", "shift-services-return-reversal");
            assertEquals(shift.shiftId,
                    database.accountDao().getJournalEntry(reversal.journalEntryId).shiftId);

            Expense expense = new ExpenseService(database).postExpense(
                    "مصروف اختبار الوردية", 25, MoneyCurrency.YER, "shift-services-expense");
            assertEquals(shift.shiftId,
                    database.accountDao().getJournalEntry(expense.journalEntryId).shiftId);

            OwnerWithdrawal withdrawal = new OwnerWithdrawalService(database).withdrawCash(
                    25, MoneyCurrency.YER, "shift-services-withdrawal");
            assertEquals(shift.shiftId,
                    database.accountDao().getJournalEntry(withdrawal.journalEntryId).shiftId);
            assertEquals(0, database.accountDao().countUnbalancedPostedJournalEntries());
        } finally {
            database.close();
        }
    }

    @Test
    public void commonShiftIdRequiresEveryCashMovementToShareOneShift() {
        assertEquals("shift-one",
                WorkShiftService.resolveCommonShiftId("shift-one", "shift-one", "shift-one"));
        assertNull(WorkShiftService.resolveCommonShiftId("shift-one", "shift-two"));
        assertNull(WorkShiftService.resolveCommonShiftId("shift-one", null));
        assertNull(WorkShiftService.resolveCommonShiftId());
    }

    @Test
    public void workShiftOpenAndCloseIdempotencyAreStoredInsideTheirTransactions() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            CashBox cashBox = AccountingAccounts.cashBox(
                    database, MoneyCurrency.YER, System.currentTimeMillis());
            WorkShiftService service = new WorkShiftService(database);
            String openKey = "123e4567-e89b-12d3-a456-426614174001";
            String openFingerprint = "cashBoxId=" + cashBox.cashBoxId + ";openingCash=500";
            WorkShift first = service.openShift(
                    cashBox.cashBoxId, 500, openKey, openFingerprint);
            WorkShift retry = service.openShift(
                    cashBox.cashBoxId, 500, openKey, openFingerprint);
            assertEquals(first.shiftId, retry.shiftId);
            boolean openConflict = false;
            try {
                service.openShift(cashBox.cashBoxId, 501, openKey,
                        "cashBoxId=" + cashBox.cashBoxId + ";openingCash=501");
            } catch (IllegalStateException expected) {
                openConflict = true;
            }
            assertTrue(openConflict);

            String movementKey = "cash-movement-idempotency-001";
            CashMovement movement = service.recordCashMovement(
                    first.shiftId, "TEST", "movement-ref-1", 50, movementKey);
            CashMovement movementRetry = service.recordCashMovement(
                    first.shiftId, "TEST", "movement-ref-1", 50, movementKey);
            assertEquals(movement.movementId, movementRetry.movementId);
            boolean movementConflict = false;
            try {
                service.recordCashMovement(
                        first.shiftId, "TEST", "movement-ref-1", 51, movementKey);
            } catch (WorkShiftService.IdempotencyConflictException expected) {
                movementConflict = true;
            }
            assertTrue(movementConflict);

            String closeKey = "123e4567-e89b-12d3-a456-426614174002";
            String closeFingerprint = "shiftId=" + first.shiftId + ";actualCash=550";
            WorkShift closed = service.closeShift(first.shiftId, 550, closeKey, closeFingerprint);
            WorkShift closeRetry = service.closeShift(
                    first.shiftId, 550, closeKey, closeFingerprint);
            assertEquals("CLOSED", closed.status);
            assertEquals(closed.shiftId, closeRetry.shiftId);
            boolean closeConflict = false;
            try {
                service.closeShift(first.shiftId, 551, closeKey,
                        "shiftId=" + first.shiftId + ";actualCash=551");
            } catch (WorkShiftService.IdempotencyConflictException expected) {
                closeConflict = true;
            }
            assertTrue(closeConflict);
        } finally {
            database.close();
        }
    }

    @Test
    public void operatingExpensesAndOwnerWithdrawalsRemainDistinct() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            new CashOpeningService(database).postOpeningCash(
                    500, MoneyCurrency.YER, "withdrawal-opening-cash");
            insertInventoryItem(database, "owner-withdrawal-item", 4, 20, 35);

            Expense expense = new ExpenseService(database).postExpense(
                    "إيجار", 50, MoneyCurrency.YER, "expense-once");
            OwnerWithdrawalService withdrawals = new OwnerWithdrawalService(database);
            OwnerWithdrawal cashWithdrawal = withdrawals.withdrawCash(
                    25, MoneyCurrency.YER, "cash-withdrawal-once");
            OwnerWithdrawal inKindWithdrawal = withdrawals.withdrawInventory(
                    "owner-withdrawal-item", 2, "stock-withdrawal-once");

            assertEquals(50L, expense.amount);
            assertEquals(OwnerWithdrawal.KIND_CASH, cashWithdrawal.kind);
            assertEquals(OwnerWithdrawal.KIND_IN_KIND, inKindWithdrawal.kind);
            assertEquals(40L, inKindWithdrawal.amount);
            assertEquals(2L, database.inventoryDao()
                    .getItem("owner-withdrawal-item").quantity);
            assertEquals(2_000_000L, database.inventoryDao()
                    .getItem("owner-withdrawal-item").quantityScaled);
            assertEquals(-2_000_000L, database.inventoryDao()
                    .getMovementByReference(inKindWithdrawal.withdrawalId,
                            "OWNER_WITHDRAWAL").quantityChangeScaled);
            assertEquals(425L, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertEquals(1, countRows(database, "expenses"));
            assertEquals(2, countRows(database, "owner_withdrawals"));
            assertBalancedJournal(database, expense.journalEntryId);
            assertBalancedJournal(database, cashWithdrawal.journalEntryId);
            assertBalancedJournal(database, inKindWithdrawal.journalEntryId);
        } finally {
            database.close();
        }
    }

    @Test
    public void customUnitCatalogIsCaseInsensitiveAndAudited() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            UnitCatalogService.ensureStandardUnits(database);
            assertEquals(8, database.inventoryDao().getAllUnits().size());
            Unit first = UnitCatalogService.addCustomUnit(database, "صندوق");
            Unit repeated = UnitCatalogService.addCustomUnit(database, "صندوق");
            assertEquals(first.unitId, repeated.unitId);
            assertEquals("صندوق", database.inventoryDao().getUnitName(first.unitId));
            assertEquals(9, database.inventoryDao().getAllUnits().size());
        } finally {
            database.close();
        }
    }

    @Test
    public void createItemAcceptsFractionalOpeningStockAndPersistsBaseUnit() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            Unit kilogram = new Unit();
            kilogram.unitId = "create-fractional-kilogram";
            kilogram.unitName = "كيلو";
            database.inventoryDao().insertUnitIfMissing(kilogram);
            InventoryItem item = new InventoryItem();
            item.itemId = "created-fractional-item";
            item.itemName = "صنف افتتاحي كسري";
            item.baseUnitId = kilogram.unitId;
            item.sellingPrice = 300;
            InventoryService service = new InventoryService(database);
            java.math.BigDecimal opening = new java.math.BigDecimal("0.375");
            service.createItem(item, opening, 120, "created-fractional-item-key");
            InventoryItem stored = database.inventoryDao().getItem(item.itemId);
            assertEquals(kilogram.unitId, stored.baseUnitId);
            assertEquals(375_000L, stored.quantityScaled);
            assertEquals(0L, stored.quantity);
            assertEquals(120L, stored.purchasePriceAverage);
            StockMovement movement = database.inventoryDao().getMovementByReference(
                    "created-fractional-item-key", "OPENING_STOCK");
            assertEquals(375_000L, movement.quantityChangeScaled);
            try (Cursor cursor = database.getOpenHelper().getReadableDatabase().query(
                    "SELECT entryId FROM journal_entries WHERE referenceType = ? AND referenceId = ?",
                    new String[]{"OPENING_STOCK", "created-fractional-item-key"})) {
                assertTrue(cursor.moveToFirst());
                assertBalancedJournal(database, cursor.getString(0));
            }
            service.createItem(item, opening, 120, "created-fractional-item-key");
            assertEquals(375_000L,
                    database.inventoryDao().getItem(item.itemId).quantityScaled);
            assertEquals(1, countRows(database, "inventory_items"));
        } finally {
            database.close();
        }
    }

    @Test
    public void fractionalOpeningStockPostsScaledQuantityAndIsIdempotent() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            insertInventoryItem(database, "fractional-opening-item", 1, 100, 150);
            InventoryService service = new InventoryService(database);
            java.math.BigDecimal quantity = new java.math.BigDecimal("0.375");
            service.postOpeningStock("fractional-opening-item", quantity, 200,
                    "fractional-opening-once");
            InventoryItem received = database.inventoryDao().getItem("fractional-opening-item");
            assertEquals(1_375_000L, received.quantityScaled);
            assertEquals(1L, received.quantity);
            assertEquals(127L, received.purchasePriceAverage);
            service.postOpeningStock("fractional-opening-item", quantity, 200,
                    "fractional-opening-once");
            assertEquals(1_375_000L, database.inventoryDao()
                    .getItem("fractional-opening-item").quantityScaled);
            assertEquals(1, countRows(database, "journal_entries"));
            assertEquals(1, countRows(database, "stock_movements"));
            StockMovement movement = database.inventoryDao().getMovementByReference(
                    "fractional-opening-once", "OPENING_STOCK");
            assertEquals(375_000L, movement.quantityChangeScaled);
            assertEquals(0L, movement.quantityChange);
        } finally {
            database.close();
        }
    }

    @Test
    public void openingStockUsesWeightedCostAndIsIdempotent() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            insertInventoryItem(database, "opening-stock-item", 3, 100, 150);
            InventoryService service = new InventoryService(database);
            service.postOpeningStock("opening-stock-item", 2, 200, "opening-batch-once");
            InventoryItem received = database.inventoryDao().getItem("opening-stock-item");
            assertEquals(5L, received.quantity);
            assertEquals(140L, received.purchasePriceAverage);

            service.postOpeningStock("opening-stock-item", 2, 200, "opening-batch-once");
            assertEquals(5L, database.inventoryDao().getItem("opening-stock-item").quantity);
            assertEquals(1, countRows(database, "journal_entries"));
            assertEquals(1, countRows(database, "stock_movements"));
            Cursor entry = database.getOpenHelper().getReadableDatabase()
                    .query("SELECT entryId FROM journal_entries");
            try {
                assertTrue(entry.moveToFirst());
                assertBalancedJournal(database, entry.getString(0));
            } finally {
                entry.close();
            }
        } finally {
            database.close();
        }
    }

    @Test
    public void failedStockUpdateRollsBackInvoiceJournalAndMovements() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            insertInventoryItem(database, "rollback-item", 5, 25, 50);
            database.getOpenHelper().getWritableDatabase().execSQL(
                    "CREATE TRIGGER force_stock_update_to_abort BEFORE UPDATE OF quantity "
                            + "ON inventory_items WHEN OLD.itemId = 'rollback-item' "
                            + "BEGIN SELECT RAISE(IGNORE); END");
            boolean failed = false;
            try {
                new SaleService(database).postSale(
                        "rollback-item", 1, false, null, "rollback-sale");
            } catch (IllegalStateException expected) {
                failed = true;
            }
            assertTrue(failed);
            assertEquals(5L, database.inventoryDao().getItem("rollback-item").quantity);
            assertEquals(0, countRows(database, "invoices"));
            assertEquals(0, countRows(database, "journal_entries"));
            assertEquals(0, countRows(database, "stock_movements"));
            assertEquals(0, countRows(database, "payments"));
            assertEquals(0, countRows(database, "cash_movements"));
        } finally {
            database.close();
        }
    }

    @Test
    public void databaseRejectsUnbalancedJournalAndKeepsItUnposted() {
        AppDatabase database = openDatabase();
        try {
            Account account = new Account();
            account.accountId = "unbalanced-test-account";
            account.accountName = "Test account";
            account.accountType = "ASSET";
            database.accountDao().insertAccount(account);

            JournalEntry entry = new JournalEntry();
            entry.entryId = "unbalanced-test-entry";
            entry.date = AppDateTime.formatUtc(System.currentTimeMillis());
            entry.description = "Unbalanced test";
            entry.referenceType = "TEST";
            entry.referenceId = "unbalanced";
            entry.totalDebit = 10;
            entry.totalCredit = 10;
            entry.isPosted = false;
            database.accountDao().insertJournalEntry(entry);

            JournalLine line = new JournalLine();
            line.lineId = "unbalanced-test-line";
            line.entryId = entry.entryId;
            line.accountId = account.accountId;
            line.debit = 10;
            database.accountDao().insertJournalLines(
                    java.util.Collections.singletonList(line));

            entry.isPosted = true;
            boolean rejected = false;
            try {
                database.accountDao().updateJournalEntry(entry);
            } catch (android.database.sqlite.SQLiteConstraintException expected) {
                rejected = true;
            }
            assertTrue(rejected);
            assertFalse(database.accountDao().getJournalEntry(entry.entryId).isPosted);
        } finally {
            database.close();
        }
    }

    @Test
    public void legacyBackupImportIsCountedAndIdempotent() throws Exception {
        AppDatabase database = openDatabase();
        try {
            String backup = "{\"inventory\":[{\"id\":11,\"name\":\"أرز\",\"qty\":5}],"
                    + "\"sales\":[{\"itemName\":\"أرز\",\"total\":10},"
                    + "{\"itemName\":\"أرز\",\"total\":10}],"
                    + "\"expenses\":[],\"debts\":[],\"audit_log\":[]}";
            LegacyBackupImporter.ImportResult first =
                    LegacyBackupImporter.importJson(database, backup);
            assertEquals(1, first.datasets.get("inventory").importedCount);
            assertEquals(2, first.datasets.get("sales").importedCount);
            assertEquals(1, first.datasets.get("inventory").afterCount);
            assertEquals(2, first.datasets.get("sales").afterCount);

            LegacyBackupImporter.ImportResult second =
                    LegacyBackupImporter.importJson(database, backup);
            assertEquals(0, second.datasets.get("inventory").importedCount);
            assertEquals(1, second.datasets.get("inventory").duplicateCount);
            assertEquals(0, second.datasets.get("sales").importedCount);
            assertEquals(2, second.datasets.get("sales").duplicateCount);
            assertEquals(1, second.datasets.get("inventory").afterCount);
            assertEquals(2, second.datasets.get("sales").afterCount);
            JSONObject exported = new JSONObject(LegacyBackupExporter.exportJson(database));
            assertEquals(1, exported.getJSONArray("inventory").length());
            assertEquals(2, exported.getJSONArray("sales").length());
        } finally {
            database.close();
        }
    }

    @Test
    public void migrationElevenToTwelvePreservesRowsAddsNullableFieldsAndRejectsDuplicateReversals()
            throws IOException {
        createVersionTwelveDatabase();
        SQLiteDatabase legacy = SQLiteDatabase.openDatabase(
                context.getDatabasePath(MIGRATION_DATABASE).getPath(), null,
                SQLiteDatabase.OPEN_READWRITE);
        legacy.execSQL("INSERT INTO inventory_items "
                + "(itemId, itemName, quantity, quantityScaled, purchasePriceAverage, "
                + "sellingPrice, minStockAlert) "
                + "VALUES ('migration-11-stock', 'Legacy stock', 7, 7000000, 23, 30, 0)");
        legacy.execSQL("INSERT INTO stock_movements "
                + "(movementId, itemId, referenceId, movementType, quantityChange, "
                + "quantityChangeScaled, costAtTheTime, currencyCode, date) "
                + "VALUES ('migration-11-movement', 'migration-11-stock', "
                + "'legacy-reference', 'LEGACY', 2, 2000000, 23, 'YER', '2026-12-28')");
        legacy.execSQL("INSERT INTO invoices "
                + "(invoiceId, idempotencyKey, requestFingerprint, type, issuedAt, "
                + "subtotal, discount, total, paid, status) VALUES "
                + "('migration-11-original-return', 'migration-11-original-key', "
                + "'migration-11-original', 'SALE_RETURN', 100, 0, 0, 0, 0, 'POSTED')");
        legacy.execSQL("INSERT INTO invoices "
                + "(invoiceId, idempotencyKey, requestFingerprint, type, issuedAt, "
                + "subtotal, discount, total, paid, status) VALUES "
                + "('migration-11-reversal-invoice', 'migration-11-reversal-key', "
                + "'migration-11-reversal', 'SALE_RETURN_REVERSAL', 101, 0, 0, 0, 0, 'POSTED')");
        try {
            legacy.execSQL("DROP TABLE return_reversals");
            legacy.execSQL("DROP INDEX index_journal_entries_sourceType");
            legacy.execSQL("DROP INDEX index_journal_entries_sourceId");
            legacy.execSQL("DROP INDEX index_journal_entries_referenceNumber");
            legacy.execSQL("ALTER TABLE journal_entries DROP COLUMN sourceType");
            legacy.execSQL("ALTER TABLE journal_entries DROP COLUMN sourceId");
            legacy.execSQL("ALTER TABLE journal_entries DROP COLUMN referenceNumber");
            legacy.execSQL("ALTER TABLE stock_movements DROP COLUMN averageCostBefore");
            legacy.execSQL("ALTER TABLE stock_movements DROP COLUMN averageCostAfter");
            legacy.execSQL("PRAGMA user_version = 11");
        } finally {
            legacy.close();
        }

        AppDatabase migrated = AppDatabase.open(context, MIGRATION_DATABASE);
        try {
            InventoryItem retained = migrated.inventoryDao().getItem("migration-11-stock");
            assertNotNull(retained);
            assertEquals(7_000_000L, retained.quantityScaled);
            assertEquals(23L, retained.purchasePriceAverage);
            StockMovement retainedMovement =
                    migrated.inventoryDao().getMovementById("migration-11-movement");
            assertNotNull(retainedMovement);
            assertEquals(2_000_000L, retainedMovement.quantityChangeScaled);

            Cursor nullableColumns = migrated.getOpenHelper().getReadableDatabase().query(
                    "SELECT averageCostBefore, averageCostAfter FROM stock_movements "
                            + "WHERE movementId = 'migration-11-movement'");
            try {
                assertTrue(nullableColumns.moveToFirst());
                assertTrue(nullableColumns.isNull(0));
                assertTrue(nullableColumns.isNull(1));
            } finally {
                nullableColumns.close();
            }
            Cursor sourceColumns = migrated.getOpenHelper().getReadableDatabase().query(
                    "SELECT sourceType, sourceId, referenceNumber FROM journal_entries LIMIT 1");
            try {
                assertFalse(sourceColumns.moveToFirst());
            } finally {
                sourceColumns.close();
            }

            ReturnReversal reversal = new ReturnReversal();
            reversal.reversalId = "migration-11-reversal-record";
            reversal.originalReturnInvoiceId = "migration-11-original-return";
            reversal.reversalInvoiceId = "migration-11-reversal-invoice";
            reversal.idempotencyKey = "migration-11-reversal-idempotency";
            reversal.reason = "اختبار ترحيل";
            reversal.actorUserId = "migration-test-actor";
            reversal.createdAt = 200;
            migrated.returnReversalDao().insert(reversal);
            assertEquals(reversal.reversalId,
                    migrated.returnReversalDao().findByOriginalReturnInvoiceId(
                            reversal.originalReturnInvoiceId).reversalId);
            assertEquals(reversal.reversalId,
                    migrated.returnReversalDao().findByIdempotencyKey(
                            reversal.idempotencyKey).reversalId);

            ReturnReversal duplicate = new ReturnReversal();
            duplicate.reversalId = "migration-11-duplicate";
            duplicate.originalReturnInvoiceId = reversal.originalReturnInvoiceId;
            duplicate.reversalInvoiceId = "migration-11-original-return";
            duplicate.idempotencyKey = "migration-11-another-idempotency";
            duplicate.reason = "duplicate";
            duplicate.actorUserId = "migration-test-actor";
            duplicate.createdAt = 201;
            boolean duplicateRejected = false;
            try {
                migrated.returnReversalDao().insert(duplicate);
            } catch (android.database.sqlite.SQLiteConstraintException expected) {
                duplicateRejected = true;
            }
            assertTrue(duplicateRejected);
            assertEquals(1, countRows(migrated, "return_reversals"));
        } finally {
            migrated.close();
        }
    }

    @Test
    public void migrationTwelveToThirteenAddsNullableShiftLinksAndPreservesHistoricalRows()
            throws IOException {
        createVersionTwelveDatabase();
        SQLiteDatabase versionTwelve = SQLiteDatabase.openDatabase(
                context.getDatabasePath(MIGRATION_DATABASE).getPath(), null,
                SQLiteDatabase.OPEN_READWRITE);
        versionTwelve.execSQL("INSERT INTO app_users "
                + "(userId, username, role, isActive, createdAt) "
                + "VALUES ('migration-12-user', 'migration-12-user', 'OWNER', 1, 100)");
        versionTwelve.execSQL("INSERT INTO cash_boxes "
                + "(cashBoxId, name, currencyCode, isActive, createdAt) "
                + "VALUES ('migration-12-cash', 'Migration cash', 'YER', 1, 100)");
        versionTwelve.execSQL("INSERT INTO work_shifts "
                + "(shiftId, userId, cashBoxId, openedAt, openingCash, status) "
                + "VALUES ('migration-12-shift', 'migration-12-user', "
                + "'migration-12-cash', 100, 500, 'OPEN')");
        versionTwelve.execSQL("INSERT INTO cash_movements "
                + "(movementId, cashBoxId, referenceType, referenceId, amount, createdAt) "
                + "VALUES ('migration-12-cash-movement', 'migration-12-cash', "
                + "'LEGACY', 'legacy-cash-reference', 125, 110)");
        versionTwelve.execSQL("INSERT INTO journal_entries "
                + "(entryId, date, description, referenceType, referenceId, sourceType, "
                + "sourceId, referenceNumber, totalDebit, totalCredit, isPosted) "
                + "VALUES ('migration-12-journal', '2026-12-30', 'Legacy journal', "
                + "'LEGACY', 'legacy-journal-reference', 'LEGACY', 'legacy-source', "
                + "'LEGACY-12', 125, 125, 0)");
        versionTwelve.close();

        AppDatabase migrated = AppDatabase.open(context, MIGRATION_DATABASE);
        try {
            SupportSQLiteDatabase database = migrated.getOpenHelper().getWritableDatabase();
            try (Cursor cashRow = database.query(
                    "SELECT amount, referenceId, shiftId FROM cash_movements "
                            + "WHERE movementId = 'migration-12-cash-movement'")) {
                assertTrue(cashRow.moveToFirst());
                assertEquals(125L, cashRow.getLong(0));
                assertEquals("legacy-cash-reference", cashRow.getString(1));
                assertNull(cashRow.getString(2));
            }
            try (Cursor journalRow = database.query(
                    "SELECT totalDebit, referenceNumber, shiftId FROM journal_entries "
                            + "WHERE entryId = 'migration-12-journal'")) {
                assertTrue(journalRow.moveToFirst());
                assertEquals(125L, journalRow.getLong(0));
                assertEquals("LEGACY-12", journalRow.getString(1));
                assertNull(journalRow.getString(2));
            }

            database.execSQL("INSERT INTO cash_movements "
                    + "(movementId, cashBoxId, referenceType, referenceId, amount, createdAt, shiftId) "
                    + "VALUES ('migration-13-cash-valid', 'migration-12-cash', "
                    + "'SHIFT_TEST', 'valid-cash', 10, 120, 'migration-12-shift')");
            database.execSQL("INSERT INTO journal_entries "
                    + "(entryId, date, description, referenceType, referenceId, sourceType, "
                    + "sourceId, referenceNumber, totalDebit, totalCredit, isPosted, shiftId) "
                    + "VALUES ('migration-13-journal-valid', '2026-12-30', 'Shift journal', "
                    + "'SHIFT_TEST', 'valid-journal', 'SHIFT_TEST', 'valid-source', "
                    + "'SHIFT-13', 10, 10, 0, 'migration-12-shift')");

            boolean cashForeignKeyRejected = false;
            try {
                database.execSQL("INSERT INTO cash_movements "
                        + "(movementId, cashBoxId, referenceType, referenceId, amount, createdAt, shiftId) "
                        + "VALUES ('migration-13-cash-invalid', 'migration-12-cash', "
                        + "'SHIFT_TEST', 'invalid-cash', 1, 130, 'missing-shift')");
            } catch (android.database.sqlite.SQLiteConstraintException expected) {
                cashForeignKeyRejected = true;
            }
            assertTrue(cashForeignKeyRejected);

            boolean journalForeignKeyRejected = false;
            try {
                database.execSQL("INSERT INTO journal_entries "
                        + "(entryId, date, description, referenceType, referenceId, sourceType, "
                        + "sourceId, referenceNumber, totalDebit, totalCredit, isPosted, shiftId) "
                        + "VALUES ('migration-13-journal-invalid', '2026-12-30', 'Invalid shift', "
                        + "'SHIFT_TEST', 'invalid-journal', 'SHIFT_TEST', 'invalid-source', "
                        + "'SHIFT-BAD', 1, 1, 0, 'missing-shift')");
            } catch (android.database.sqlite.SQLiteConstraintException expected) {
                journalForeignKeyRejected = true;
            }
            assertTrue(journalForeignKeyRejected);
            assertEquals(2, countRows(migrated, "cash_movements"));
            assertEquals(2, countRows(migrated, "journal_entries"));
        } finally {
            migrated.close();
        }
    }


    @Test
    public void migrationTenToFourteenPreservesAccountingInventoryAndHistoricalNullShiftLinks()
            throws IOException {
        createVersionTwelveDatabase();
        SQLiteDatabase legacy = SQLiteDatabase.openDatabase(
                context.getDatabasePath(MIGRATION_DATABASE).getPath(), null,
                SQLiteDatabase.OPEN_READWRITE);
        legacy.execSQL("INSERT INTO inventory_items "
                + "(itemId, itemName, barcode, quantity, quantityScaled, "
                + "purchasePriceAverage, sellingPrice, minStockAlert) VALUES "
                + "('migration-10-stock', 'Legacy v10 stock', 'legacy-v10-barcode', "
                + "7, 7000000, 23, 30, 0)");
        legacy.execSQL("INSERT INTO stock_movements "
                + "(movementId, itemId, referenceId, movementType, quantityChange, "
                + "quantityChangeScaled, costAtTheTime, date) VALUES "
                + "('migration-10-movement', 'migration-10-stock', 'legacy-v10-ref', "
                + "'LEGACY', 2, 2000000, 23, '2026-12-01')");
        legacy.execSQL("INSERT INTO accounts "
                + "(accountId, accountName, accountType, balance) VALUES "
                + "('migration-10-debit', 'Legacy debit', 'ASSET', 425), "
                + "('migration-10-credit', 'Legacy credit', 'LIABILITY', -425)");
        legacy.execSQL("INSERT INTO journal_entries "
                + "(entryId, date, description, referenceType, referenceId, "
                + "totalDebit, totalCredit, isPosted) VALUES "
                + "('migration-10-entry', '2026-12-01', 'Legacy v10 journal', "
                + "'LEGACY', 'legacy-v10-entry', 425, 425, 0)");
        legacy.execSQL("INSERT INTO journal_lines "
                + "(lineId, entryId, accountId, debit, credit) VALUES "
                + "('migration-10-line-debit', 'migration-10-entry', "
                + "'migration-10-debit', 425, 0), "
                + "('migration-10-line-credit', 'migration-10-entry', "
                + "'migration-10-credit', 0, 425)");
        legacy.execSQL("INSERT INTO cash_boxes "
                + "(cashBoxId, name, currencyCode, isActive, createdAt) VALUES "
                + "('migration-10-cash', 'Legacy cash', 'YER', 1, 100)");
        legacy.execSQL("INSERT INTO cash_movements "
                + "(movementId, cashBoxId, referenceType, referenceId, amount, createdAt) VALUES "
                + "('migration-10-cash-movement', 'migration-10-cash', "
                + "'LEGACY', 'legacy-v10-cash', 125, 110)");

        // Reconstruct a genuine version-10 shape from the exported v12 fixture:
        // remove only columns/tables introduced by migrations 10->11 and 11->12.
        legacy.execSQL("DROP TABLE return_reversals");
        legacy.execSQL("DROP INDEX index_journal_entries_sourceType");
        legacy.execSQL("DROP INDEX index_journal_entries_sourceId");
        legacy.execSQL("DROP INDEX index_journal_entries_referenceNumber");
        legacy.execSQL("ALTER TABLE journal_entries DROP COLUMN sourceType");
        legacy.execSQL("ALTER TABLE journal_entries DROP COLUMN sourceId");
        legacy.execSQL("ALTER TABLE journal_entries DROP COLUMN referenceNumber");
        legacy.execSQL("ALTER TABLE stock_movements DROP COLUMN averageCostBefore");
        legacy.execSQL("ALTER TABLE stock_movements DROP COLUMN averageCostAfter");
        legacy.execSQL("DROP TABLE item_barcodes");
        legacy.execSQL("ALTER TABLE invoice_lines DROP COLUMN selectedUnitId");
        legacy.execSQL("ALTER TABLE invoice_lines DROP COLUMN selectedUnitName");
        legacy.execSQL("ALTER TABLE unit_conversions DROP COLUMN isActive");
        legacy.execSQL("PRAGMA user_version = 10");
        legacy.close();

        AppDatabase migrated = AppDatabase.open(context, MIGRATION_DATABASE);
        try {
            SupportSQLiteDatabase database = migrated.getOpenHelper().getWritableDatabase();
            assertEquals(15, database.getVersion());
            assertEquals(1, countRows(migrated, "inventory_items"));
            assertEquals(1, countRows(migrated, "stock_movements"));
            assertEquals(2, countRows(migrated, "accounts"));
            assertEquals(1, countRows(migrated, "journal_entries"));
            assertEquals(2, countRows(migrated, "journal_lines"));
            assertEquals(1, countRows(migrated, "cash_movements"));

            try (Cursor stock = database.query(
                    "SELECT quantity, quantityScaled, purchasePriceAverage "
                            + "FROM inventory_items WHERE itemId = 'migration-10-stock'")) {
                assertTrue(stock.moveToFirst());
                assertEquals(7L, stock.getLong(0));
                assertEquals(7_000_000L, stock.getLong(1));
                assertEquals(23L, stock.getLong(2));
            }
            try (Cursor movements = database.query(
                    "SELECT quantityChange, quantityChangeScaled FROM stock_movements "
                            + "WHERE movementId = 'migration-10-movement'")) {
                assertTrue(movements.moveToFirst());
                assertEquals(2L, movements.getLong(0));
                assertEquals(2_000_000L, movements.getLong(1));
            }
            try (Cursor balances = database.query(
                    "SELECT SUM(balance) FROM accounts WHERE accountId LIKE 'migration-10-%'")) {
                assertTrue(balances.moveToFirst());
                assertEquals(0L, balances.getLong(0));
            }
            try (Cursor journal = database.query(
                    "SELECT totalDebit, totalCredit, shiftId FROM journal_entries "
                            + "WHERE entryId = 'migration-10-entry'")) {
                assertTrue(journal.moveToFirst());
                assertEquals(425L, journal.getLong(0));
                assertEquals(425L, journal.getLong(1));
                assertTrue(journal.isNull(2));
            }
            try (Cursor lines = database.query(
                    "SELECT SUM(debit), SUM(credit) FROM journal_lines "
                            + "WHERE entryId = 'migration-10-entry'")) {
                assertTrue(lines.moveToFirst());
                assertEquals(425L, lines.getLong(0));
                assertEquals(425L, lines.getLong(1));
            }
            try (Cursor cash = database.query(
                    "SELECT amount, shiftId FROM cash_movements "
                            + "WHERE movementId = 'migration-10-cash-movement'")) {
                assertTrue(cash.moveToFirst());
                assertEquals(125L, cash.getLong(0));
                assertTrue(cash.isNull(1));
            }
            assertEquals(1, countRows(migrated, "item_barcodes"));

            boolean invalidShiftRejected = false;
            try {
                database.execSQL("INSERT INTO cash_movements "
                        + "(movementId, cashBoxId, referenceType, referenceId, amount, createdAt, shiftId) "
                        + "VALUES ('migration-10-invalid-shift', 'migration-10-cash', "
                        + "'TEST', 'invalid-shift', 1, 120, 'missing-shift')");
            } catch (android.database.sqlite.SQLiteConstraintException expected) {
                invalidShiftRejected = true;
            }
            assertTrue(invalidShiftRejected);
        } finally {
            migrated.close();
        }
    }

    @Test
    public void invoiceNumbersRemainSequentialStableAndPersistent() {
        AppDatabase firstDatabase = openDatabase();
        try {
            firstDatabase.runInTransaction(() -> {
                assertEquals("SAL-00000001", InvoiceNumberService.assign(
                        firstDatabase, "SALE_CASH", "numbered-sale-1"));
                assertEquals("SAL-00000001", InvoiceNumberService.assign(
                        firstDatabase, "SALE_CASH", "numbered-sale-1"));
                assertEquals("SAL-00000002", InvoiceNumberService.assign(
                        firstDatabase, "SALE_CREDIT", "numbered-sale-2"));
                assertEquals("PUR-00000001", InvoiceNumberService.assign(
                        firstDatabase, "PURCHASE", "numbered-purchase-1"));
            });
        } finally {
            firstDatabase.close();
        }

        AppDatabase reopenedDatabase = openDatabase();
        try {
            assertEquals("SAL-00000001",
                    InvoiceNumberService.getNumber(reopenedDatabase, "numbered-sale-1"));
            reopenedDatabase.runInTransaction(() -> assertEquals("SAL-00000003",
                    InvoiceNumberService.assign(
                            reopenedDatabase, "SALE_CASH", "numbered-sale-3")));
        } finally {
            reopenedDatabase.close();
        }
    }

    private AppDatabase openDatabase() {
        AppDatabase database = AppDatabase.open(context, TEST_DATABASE);
        TenantIdentityProvider.configure(database, "room-test-tenant",
                "room-test-installation", "room-test-branch");
        return database;
    }

    private static void establishOwner(AppDatabase database) {
        AppUser owner = new AppUser();
        owner.userId = "room-test-owner";
        owner.username = "room-test-owner";
        owner.role = AppUser.ROLE_OWNER;
        owner.createdAt = System.currentTimeMillis();
        database.erpDao().insertAppUser(owner);
        SessionManager.establish(owner.userId);
    }

    private static void insertInventoryItem(AppDatabase database, String id, long quantity,
                                            long cost, long sellingPrice) {
        InventoryItem item = new InventoryItem();
        item.itemId = id;
        item.itemName = id;
        item.quantity = quantity;
        item.quantityScaled = QuantityMath.toScaled(java.math.BigDecimal.valueOf(quantity));
        item.purchasePriceAverage = cost;
        item.sellingPrice = sellingPrice;
        database.inventoryDao().insertItem(item);
    }

    private static BusinessPartner createPartner(AppDatabase database, String id, String type) {
        BusinessPartner partner = new BusinessPartner();
        partner.partnerId = id;
        partner.name = id;
        partner.type = type;
        partner.createdAt = System.currentTimeMillis();
        database.erpDao().insertPartner(partner);
        return partner;
    }

    private static int countRows(AppDatabase database, String table) {
        Cursor cursor = database.getOpenHelper().getReadableDatabase()
                .query("SELECT COUNT(*) FROM " + table);
        try {
            assertTrue(cursor.moveToFirst());
            return cursor.getInt(0);
        } finally {
            cursor.close();
        }
    }

    private static void assertBalancedJournal(AppDatabase database, String entryId) {
        Cursor cursor = database.getOpenHelper().getReadableDatabase().query(
                "SELECT totalDebit, totalCredit, isPosted FROM journal_entries WHERE entryId = '"
                        + entryId + "'");
        try {
            assertTrue(cursor.moveToFirst());
            assertEquals(cursor.getLong(0), cursor.getLong(1));
            assertEquals(1, cursor.getInt(2));
            Cursor lines = database.getOpenHelper().getReadableDatabase().query(
                    "SELECT COALESCE(SUM(debit), 0), COALESCE(SUM(credit), 0) "
                            + "FROM journal_lines WHERE entryId = '" + entryId + "'");
            try {
                assertTrue(lines.moveToFirst());
                assertEquals(cursor.getLong(0), lines.getLong(0));
                assertEquals(cursor.getLong(1), lines.getLong(1));
            } finally {
                lines.close();
            }
        } finally {
            cursor.close();
        }
    }

    private void createVersionFourDatabase() {
        SQLiteOpenHelper legacyDatabase = new SQLiteOpenHelper(context, TEST_DATABASE, null, 4) {
            @Override
            public void onCreate(SQLiteDatabase database) {
                database.execSQL("CREATE TABLE accounts (accountId TEXT NOT NULL PRIMARY KEY, "
                        + "accountName TEXT, accountType TEXT, parentAccountId TEXT, "
                        + "balance INTEGER NOT NULL)");
                database.execSQL("CREATE TABLE journal_entries (entryId TEXT NOT NULL PRIMARY KEY, "
                        + "date TEXT, description TEXT, referenceType TEXT, referenceId TEXT, "
                        + "totalDebit INTEGER NOT NULL, totalCredit INTEGER NOT NULL, "
                        + "isPosted INTEGER NOT NULL)");
                database.execSQL("CREATE TABLE journal_lines (lineId TEXT NOT NULL PRIMARY KEY, "
                        + "entryId TEXT, accountId TEXT, debit INTEGER NOT NULL, credit INTEGER NOT NULL)");
                database.execSQL("CREATE TABLE inventory_items (itemId TEXT NOT NULL PRIMARY KEY, "
                        + "itemName TEXT, barcode TEXT, category TEXT, baseUnitId TEXT, "
                        + "quantity INTEGER NOT NULL, purchasePriceAverage INTEGER NOT NULL, "
                        + "sellingPrice INTEGER NOT NULL, minStockAlert INTEGER NOT NULL, expiryDate TEXT)");
                database.execSQL("CREATE TABLE units (unitId TEXT NOT NULL PRIMARY KEY, unitName TEXT)");
                database.execSQL("CREATE TABLE stock_movements (movementId TEXT NOT NULL PRIMARY KEY, "
                        + "itemId TEXT, referenceId TEXT, movementType TEXT, "
                        + "quantityChange INTEGER NOT NULL, costAtTheTime INTEGER NOT NULL, date TEXT)");

                database.execSQL("INSERT INTO accounts VALUES "
                        + "('legacy-account', 'Legacy account', 'ASSET', NULL, 31)");
                database.execSQL("INSERT INTO journal_entries VALUES "
                        + "('legacy-entry', '2026-01-01', 'Legacy entry', 'TEST', 'legacy-ref', "
                        + "31, 31, 1)");
                database.execSQL("INSERT INTO journal_lines VALUES "
                        + "('legacy-line', 'legacy-entry', 'legacy-account', 31, 0)");
                database.execSQL("INSERT INTO inventory_items VALUES "
                        + "('legacy-item', 'Legacy item', 'legacy-barcode', 'General', 'unit', "
                        + "31, 12, 20, 2, NULL)");
                database.execSQL("INSERT INTO units VALUES ('unit', 'piece')");
                database.execSQL("INSERT INTO stock_movements VALUES "
                        + "('legacy-movement', 'legacy-item', 'legacy-ref', 'ADJUSTMENT', -4, 12, "
                        + "'2026-01-01')");
            }

            @Override
            public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
                throw new IllegalStateException("Unexpected legacy test database upgrade");
            }
        };
        legacyDatabase.getWritableDatabase();
        legacyDatabase.close();
    }

    private void createVersionSixDatabase() throws IOException {
        SQLiteOpenHelper legacyDatabase = new SQLiteOpenHelper(context, MIGRATION_DATABASE, null, 6) {
            @Override
            public void onCreate(SQLiteDatabase database) {
                try (InputStream schemaStream = RoomPersistenceTest.class.getClassLoader()
                        .getResourceAsStream(
                                "com.esmaeil.groceryapp.AppDatabase/6.json")) {
                    if (schemaStream == null) {
                        throw new IOException("Room version 6 schema resource is missing");
                    }
                    ByteArrayOutputStream schemaBytes = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = schemaStream.read(buffer)) != -1) {
                        schemaBytes.write(buffer, 0, read);
                    }
                    JSONObject exported = new JSONObject(
                            new String(schemaBytes.toByteArray(), StandardCharsets.UTF_8));
                    JSONObject schema = exported.getJSONObject("database");
                    org.json.JSONArray entities = schema.getJSONArray("entities");
                    for (int index = 0; index < entities.length(); index++) {
                        JSONObject entity = entities.getJSONObject(index);
                        database.execSQL(entity.getString("createSql").replace(
                                "${TABLE_NAME}", entity.getString("tableName")));
                    }
                    for (int index = 0; index < entities.length(); index++) {
                        org.json.JSONArray indices = entities.getJSONObject(index)
                                .optJSONArray("indices");
                        if (indices == null) {
                            continue;
                        }
                        for (int indexInEntity = 0; indexInEntity < indices.length();
                             indexInEntity++) {
                            JSONObject entityIndex = indices.getJSONObject(indexInEntity);
                            database.execSQL(entityIndex.getString("createSql").replace(
                                    "${TABLE_NAME}", entities.getJSONObject(index)
                                            .getString("tableName")));
                        }
                    }
                    org.json.JSONArray setupQueries = schema.getJSONArray("setupQueries");
                    for (int index = 0; index < setupQueries.length(); index++) {
                        database.execSQL(setupQueries.getString(index));
                    }
                } catch (IOException | org.json.JSONException exception) {
                    throw new IllegalStateException("Could not create exported Room v6 schema",
                            exception);
                }
            }

            @Override
            public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
                throw new IllegalStateException("Unexpected legacy test database upgrade");
            }
        };
        legacyDatabase.getWritableDatabase();
        legacyDatabase.close();
    }

    @Test
    public void partnerTypeChangeRequiresZeroPostedBalancesAndAuditsReason() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            BusinessPartner partner = createPartner(database, "reclassify-empty", BusinessPartner.TYPE_CUSTOMER);
            int auditBefore = countRows(database, "audit_events");
            new PartnerTypeService(database).changeType(partner.partnerId,
                    BusinessPartner.TYPE_SUPPLIER, "تصحيح تصنيف الطرف");
            assertEquals(BusinessPartner.TYPE_SUPPLIER,
                    database.erpDao().getPartner(partner.partnerId).type);
            assertEquals(auditBefore + 1, countRows(database, "audit_events"));
        } finally {
            database.close();
        }
    }

    @Test
    public void partnerArchiveBlocksOutstandingBalanceAndRestoresWithoutDeletingHistory() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            insertInventoryItem(database, "partner-archive-item", 5, 20, 40);
            Invoice creditSale = new SaleService(database).postSale(
                    "partner-archive-item", 1, true, "عميل لا يمكن إيقافه", "partner-archive-open");
            PartnerArchiveService archive = new PartnerArchiveService(database);
            boolean blocked = false;
            try {
                archive.archivePartner(creditSale.partnerId, "اختبار منع إيقاف مديونية");
            } catch (IllegalStateException expected) {
                blocked = expected.getMessage().contains("فواتير مرحلة غير مسددة");
            }
            assertTrue(blocked);
            assertTrue(database.erpDao().getPartner(creditSale.partnerId).isActive);

            BusinessPartner clearPartner = new BusinessPartner();
            clearPartner.partnerId = "partner-archive-clear";
            clearPartner.name = "عميل بلا رصيد";
            clearPartner.type = BusinessPartner.TYPE_CUSTOMER;
            database.erpDao().insertPartner(clearPartner);
            archive.archivePartner(clearPartner.partnerId, "توقف مؤقت للنشاط");
            assertFalse(database.erpDao().getPartner(clearPartner.partnerId).isActive);
            assertEquals(1, database.erpDao().getArchivedPartners().size());
            archive.restorePartner(clearPartner.partnerId, "عاد للتعامل");
            assertTrue(database.erpDao().getPartner(clearPartner.partnerId).isActive);
            assertEquals(0, database.erpDao().countAuditEventsForEntity(
                    "BUSINESS_PARTNER", "missing-partner"));
            assertEquals(2, database.erpDao().countAuditEventsForEntity(
                    "BUSINESS_PARTNER", clearPartner.partnerId));
            assertNotNull(database.erpDao().getInvoice(creditSale.invoiceId));
        } finally {
            database.close();
        }
    }

    @Test
    public void partnerTypeChangeRejectsOutstandingPostedInvoiceWithoutChangingType() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            BusinessPartner partner = createPartner(database, "reclassify-open", BusinessPartner.TYPE_CUSTOMER);
            Invoice invoice = new Invoice();
            invoice.invoiceId = "reclassify-open-invoice";
            invoice.idempotencyKey = "reclassify-open-key";
            invoice.requestFingerprint = "reclassify-open-fingerprint";
            invoice.type = "SALE_CREDIT";
            invoice.partnerId = partner.partnerId;
            invoice.issuedAt = System.currentTimeMillis();
            invoice.currencyCode = MoneyCurrency.YER;
            invoice.total = 500;
            invoice.status = "POSTED";
            database.erpDao().insertInvoice(invoice);
            try {
                new PartnerTypeService(database).changeType(partner.partnerId,
                        BusinessPartner.TYPE_SUPPLIER, "تصحيح تصنيف الطرف");
                throw new AssertionError("Expected outstanding invoice guard");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("فواتير"));
            }
            assertEquals(BusinessPartner.TYPE_CUSTOMER,
                    database.erpDao().getPartner(partner.partnerId).type);
            assertEquals(0, countRows(database, "audit_events"));
        } finally {
            database.close();
        }
    }

    @Test
    public void settlingCreditInvoiceAsCashPostsFullReceiptAndAuditsReasonAtomically() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            BusinessPartner customer = createPartner(database, "credit-to-cash-customer",
                    BusinessPartner.TYPE_CUSTOMER);
            Invoice invoice = new Invoice();
            invoice.invoiceId = "credit-to-cash-invoice";
            invoice.idempotencyKey = "credit-to-cash-invoice-key";
            invoice.requestFingerprint = "credit-to-cash-invoice-fingerprint";
            invoice.type = "SALE_CREDIT";
            invoice.partnerId = customer.partnerId;
            invoice.issuedAt = System.currentTimeMillis();
            invoice.currencyCode = MoneyCurrency.YER;
            invoice.total = 1250;
            invoice.status = "POSTED";
            database.erpDao().insertInvoice(invoice);

            PaymentService service = new PaymentService(database);
            Payment receipt = service.settleCreditInvoiceAsCash(invoice.invoiceId,
                    "تحصيل كامل الفاتورة نقداً", "credit-to-cash-receipt-key");
            Invoice settled = database.erpDao().getInvoice(invoice.invoiceId);
            assertEquals("SALE_CREDIT", settled.type);
            assertEquals(1250L, settled.paid);
            assertEquals("PAID", settled.paymentStatus);
            assertEquals(1250L, database.erpDao().getCashBalance(MoneyCurrency.YER));
            JournalEntry posted = database.accountDao().getJournalEntry(receipt.journalEntryId);
            assertNotNull(posted);
            assertTrue(posted.isPosted);
            assertEquals(posted.totalDebit, posted.totalCredit);
            int auditCount = countRows(database, "audit_events");
            Payment retry = service.settleCreditInvoiceAsCash(invoice.invoiceId,
                    "تحصيل كامل الفاتورة نقداً", "credit-to-cash-receipt-key");
            assertEquals(receipt.paymentId, retry.paymentId);
            assertEquals(auditCount, countRows(database, "audit_events"));
        } finally {
            database.close();
        }
    }

    @Test
    public void partnerStatementIdentifiesSaudiRiyalAccountsSeparately() {
        AppDatabase database = openDatabase();
        try {
            BusinessPartner customer = new BusinessPartner();
            customer.partnerId = "statement-sar-customer";
            customer.name = "عميل الريال السعودي";
            customer.type = BusinessPartner.TYPE_CUSTOMER;
            database.erpDao().insertPartner(customer);

            Account receivables = new Account();
            receivables.accountId = MoneyCurrency.accountId("system-receivables", MoneyCurrency.SAR);
            receivables.accountName = "ذمم العملاء (SAR)";
            receivables.accountType = "ASSET";
            database.accountDao().insertAccount(receivables);

            Account sales = new Account();
            sales.accountId = MoneyCurrency.accountId("system-sales", MoneyCurrency.SAR);
            sales.accountName = "المبيعات (SAR)";
            sales.accountType = "INCOME";
            database.accountDao().insertAccount(sales);

            database.runInTransaction(() -> {
                JournalEntry entry = new JournalEntry();
                entry.entryId = "statement-sar-entry";
                entry.date = "2026-12-12T11:00:00Z";
                entry.description = "فاتورة بالريال السعودي";
                entry.referenceType = "SALE_CREDIT";
                entry.referenceId = "TEST-SAR-001";
                entry.totalDebit = 250;
                entry.totalCredit = 250;
                entry.isPosted = false;
                database.accountDao().insertJournalEntry(entry);
                JournalLine receivableLine = AccountingAccounts.line(entry.entryId,
                        receivables.accountId, customer.partnerId, 250, 0);
                JournalLine salesLine = AccountingAccounts.line(entry.entryId,
                        sales.accountId, null, 0, 250);
                AccountingEngine.postLines(database, entry,
                        Arrays.asList(receivableLine, salesLine));
            });

            List<PartnerStatementRow> rows =
                    database.erpDao().getPartnerStatementRows(customer.partnerId);
            assertEquals(1, rows.size());
            assertEquals("SAR", rows.get(0).currencyCode);
            assertEquals(250L, rows.get(0).debit);
            assertEquals("TEST-SAR-001", rows.get(0).referenceId);
        } finally {
            database.close();
        }
    }

    @Test
    public void barcodeDeactivationAndUnitConversionChangesPreserveItemHistory() {
        AppDatabase database = openDatabase();
        try {
            InventoryItem item = new InventoryItem();
            item.itemId = "catalog-safe-item";
            item.itemName = "صنف اختبار الكتالوج";
            item.barcode = "CATALOG-LEGACY";
            item.quantity = 3;
            item.quantityScaled = 3_000_000L;
            item.purchasePriceAverage = 25;
            item.sellingPrice = 40;
            database.inventoryDao().insertItem(item);

            ItemBarcode barcode = new ItemBarcode();
            barcode.barcodeId = "catalog-barcode-id";
            barcode.itemId = item.itemId;
            barcode.barcode = "CATALOG-EXTRA";
            barcode.createdAt = System.currentTimeMillis();
            database.inventoryDao().insertBarcode(barcode);
            assertEquals(item.itemId,
                    database.inventoryDao().getItemByBarcode("CATALOG-EXTRA").itemId);

            assertEquals(1, database.inventoryDao().disableBarcode(barcode.barcodeId));
            assertNull(database.inventoryDao().getItemByBarcode("CATALOG-EXTRA"));
            assertEquals(item.itemId,
                    database.inventoryDao().getItemByBarcode("CATALOG-LEGACY").itemId);

            Unit unit = new Unit();
            unit.unitId = "catalog-case-unit";
            unit.unitName = "كرتون";
            database.getOpenHelper().getWritableDatabase().execSQL(
                    "INSERT INTO units (unitId, unitName) VALUES (?, ?)",
                    new Object[]{unit.unitId, unit.unitName});
            UnitConversion conversion = new UnitConversion();
            conversion.conversionId = "catalog-case-conversion";
            conversion.itemId = item.itemId;
            conversion.unitId = unit.unitId;
            conversion.baseUnitsPerUnit = 12;
            conversion.baseUnitsPerUnitScaled = 12_000_000L;
            database.getOpenHelper().getWritableDatabase().execSQL(
                    "INSERT INTO unit_conversions (conversionId,itemId,unitId,baseUnitsPerUnit,"
                            + "baseUnitsPerUnitScaled,isActive) VALUES (?,?,?,?,?,1)",
                    new Object[]{conversion.conversionId, conversion.itemId, conversion.unitId,
                            conversion.baseUnitsPerUnit, conversion.baseUnitsPerUnitScaled});
            assertEquals(1, database.inventoryDao().getActiveUnitConversions(item.itemId).size());
            conversion.isActive = false;
            assertEquals(1, database.inventoryDao().updateUnitConversion(conversion));
            assertTrue(database.inventoryDao().getActiveUnitConversions(item.itemId).isEmpty());

            InventoryItem stored = database.inventoryDao().getItem(item.itemId);
            assertEquals(3L, stored.quantity);
            assertEquals(3_000_000L, stored.quantityScaled);
            assertEquals(25L, stored.purchasePriceAverage);
            assertNotNull(database.inventoryDao().getBarcodesForItem(item.itemId).get(0));
        } finally {
            database.close();
        }
    }

    @Test
    public void fractionalSaleRejectsStockBelowRequestedQuantityWithoutPartialWrites() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            insertInventoryItem(database, "fractional-no-oversell", 1, 100, 150);
            assertEquals(1, database.inventoryDao().updateStockScaled(
                    "fractional-no-oversell", 1, 1_500_000L, 100));
            boolean rejected = false;
            try {
                new SaleService(database).postSaleFullyPaid(
                        Collections.singletonList(new SaleService.SaleLine(
                                "fractional-no-oversell",
                                new java.math.BigDecimal("1.500001"), null)),
                        MoneyCurrency.YER, "fractional-no-oversell-key");
            } catch (IllegalStateException expected) {
                rejected = true;
            }
            assertTrue(rejected);
            assertEquals(1_500_000L, database.inventoryDao()
                    .getItem("fractional-no-oversell").quantityScaled);
            assertEquals(0, countRows(database, "invoices"));
            assertEquals(0, countRows(database, "stock_movements"));
            assertEquals(0, countRows(database, "journal_entries"));
        } finally {
            database.close();
        }
    }

    @Test
    public void mixedSaleReturnRefundsAvailableCashAndPostsExcessAsCustomerCredit() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            insertInventoryItem(database, "mixed-refund-item", 3, 4, 10);
            SaleService.SaleLine line = new SaleService.SaleLine("mixed-refund-item", 3);
            Invoice sale = new SaleService(database).postSale(
                    Collections.singletonList(line), 25, "عميل رصيد مرتجع",
                    MoneyCurrency.YER, "mixed-refund-sale");
            assertEquals(30L, sale.total);
            assertEquals(25L, sale.paid);
            assertNotNull(sale.partnerId);
            assertEquals(25L, database.erpDao().getCashBalance(MoneyCurrency.YER));

            CashMovement cashUse = new CashMovement();
            cashUse.movementId = "mixed-refund-cash-use";
            cashUse.cashBoxId = sale.cashBoxId;
            cashUse.referenceType = "TEST_CASH_USE";
            cashUse.referenceId = "mixed-refund-cash-use";
            cashUse.amount = -20;
            cashUse.createdAt = System.currentTimeMillis();
            database.erpDao().insertCashMovement(cashUse);
            assertEquals(5L, database.erpDao().getCashBalance(MoneyCurrency.YER));

            InvoiceLine soldLine = database.erpDao().getInvoiceLines(sale.invoiceId).get(0);
            Invoice returned = new ReturnService(database).returnSale(sale.invoiceId,
                    Collections.singletonList(new ReturnService.ReturnLine(
                            soldLine.lineId, 3, true)), "mixed-refund-return");

            assertEquals(5L, returned.paid);
            assertEquals("CREDIT_BALANCE", returned.paymentStatus);
            assertEquals(0L, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertEquals(3_000_000L,
                    database.inventoryDao().getItem("mixed-refund-item").quantityScaled);
            try (Cursor cursor = database.getOpenHelper().getReadableDatabase().query(
                    "SELECT COALESCE(SUM(credit), 0) FROM journal_lines "
                            + "WHERE entryId = ? AND partnerId = ?",
                    new String[]{returned.journalEntryId, sale.partnerId})) {
                assertTrue(cursor.moveToFirst());
                assertEquals(25L, cursor.getLong(0));
            }
            assertBalancedJournal(database, sale.journalEntryId);
            assertBalancedJournal(database, returned.journalEntryId);
        } finally {
            database.close();
        }
    }

    @Test
    public void fractionalSaleAndReturnUseUnitSnapshotsAndScaledStock() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            Unit piece = new Unit();
            piece.unitId = "fraction-piece";
            piece.unitName = "حبة";
            Unit carton = new Unit();
            carton.unitId = "fraction-carton";
            carton.unitName = "كرتون";
            database.getOpenHelper().getWritableDatabase().execSQL(
                    "INSERT INTO units (unitId, unitName) VALUES (?, ?)",
                    new Object[]{piece.unitId, piece.unitName});
            database.getOpenHelper().getWritableDatabase().execSQL(
                    "INSERT INTO units (unitId, unitName) VALUES (?, ?)",
                    new Object[]{carton.unitId, carton.unitName});

            InventoryItem item = new InventoryItem();
            item.itemId = "fraction-sale-item";
            item.itemName = "صنف كسري";
            item.baseUnitId = piece.unitId;
            item.quantity = 12;
            item.quantityScaled = 12_000_000L;
            item.purchasePriceAverage = 4;
            item.sellingPrice = 10;
            database.inventoryDao().insertItem(item);
            UnitConversion conversion = new UnitConversion();
            conversion.conversionId = "fraction-sale-conversion";
            conversion.itemId = item.itemId;
            conversion.unitId = carton.unitId;
            conversion.baseUnitsPerUnit = 12;
            conversion.baseUnitsPerUnitScaled = 12_000_000L;
            database.erpDao().insertUnitConversion(conversion);

            Invoice sale = new SaleService(database).postSaleFullyPaid(
                    Arrays.asList(
                            new SaleService.SaleLine(item.itemId,
                                    new java.math.BigDecimal("0.25"), carton.unitId),
                            new SaleService.SaleLine(item.itemId,
                                    new java.math.BigDecimal("3"), piece.unitId)),
                    MoneyCurrency.YER, "fraction-sale-key");
            InvoiceLine soldLine = database.erpDao().getInvoiceLines(sale.invoiceId).get(0);
            assertEquals(250_000L, soldLine.enteredQuantityScaled);
            assertEquals(12_000_000L, soldLine.conversionFactorScaled);
            assertEquals(3_000_000L, soldLine.baseQuantityScaled);
            assertEquals(carton.unitId, soldLine.selectedUnitId);
            assertEquals("كرتون", soldLine.selectedUnitName);
            assertEquals(60L, sale.total);
            assertEquals(6_000_000L,
                    database.inventoryDao().getItem(item.itemId).quantityScaled);

            Invoice firstPartialReturn = new ReturnService(database).returnSale(sale.invoiceId,
                    Collections.singletonList(new ReturnService.ReturnLine(soldLine.lineId,
                            new java.math.BigDecimal("0.125"), carton.unitId, true)),
                    "fraction-return-part-1");
            InvoiceLine firstReturnLine = database.erpDao()
                    .getInvoiceLines(firstPartialReturn.invoiceId).get(0);
            assertEquals(1_500_000L, firstReturnLine.baseQuantityScaled);
            assertEquals(15L, firstPartialReturn.total);
            assertEquals(1_500_000L,
                    database.erpDao().getReturnedQuantityScaled(soldLine.lineId));
            assertEquals(7_500_000L,
                    database.inventoryDao().getItem(item.itemId).quantityScaled);

            Invoice secondPartialReturn = new ReturnService(database).returnSale(sale.invoiceId,
                    Collections.singletonList(new ReturnService.ReturnLine(soldLine.lineId,
                            new java.math.BigDecimal("0.125"), carton.unitId, true)),
                    "fraction-return-part-2");
            InvoiceLine secondReturnLine = database.erpDao()
                    .getInvoiceLines(secondPartialReturn.invoiceId).get(0);
            assertEquals(1_500_000L, secondReturnLine.baseQuantityScaled);
            assertEquals(15L, secondPartialReturn.total);
            assertEquals(3_000_000L,
                    database.erpDao().getReturnedQuantityScaled(soldLine.lineId));
            assertEquals(9_000_000L,
                    database.inventoryDao().getItem(item.itemId).quantityScaled);
            InvoiceProfitService.InvoiceProfit profit =
                    new InvoiceProfitService(database).calculate(sale.invoiceId);
            assertEquals(30L, profit.netRevenue);
            assertEquals(12L, profit.costOfGoodsSold);
            assertEquals(18L, profit.grossProfit);
            assertEquals(MoneyCurrency.YER, profit.currencyCode);
            assertBalancedJournal(database, sale.journalEntryId);
            assertBalancedJournal(database, firstPartialReturn.journalEntryId);
            assertBalancedJournal(database, secondPartialReturn.journalEntryId);
        } finally {
            database.close();
        }
    }

    @Test
    public void fractionalPurchaseUsesSelectedUnitPriceAndBaseUnitLandedCost() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            BusinessPartner supplier = createPartner(database, "fraction-purchase-supplier",
                    BusinessPartner.TYPE_SUPPLIER);
            Unit piece = new Unit();
            piece.unitId = "fraction-purchase-piece";
            piece.unitName = "حبة";
            Unit carton = new Unit();
            carton.unitId = "fraction-purchase-carton";
            carton.unitName = "كرتون";
            database.getOpenHelper().getWritableDatabase().execSQL(
                    "INSERT INTO units (unitId, unitName) VALUES (?, ?)",
                    new Object[]{piece.unitId, piece.unitName});
            database.getOpenHelper().getWritableDatabase().execSQL(
                    "INSERT INTO units (unitId, unitName) VALUES (?, ?)",
                    new Object[]{carton.unitId, carton.unitName});
            InventoryItem item = new InventoryItem();
            item.itemId = "fraction-purchase-item";
            item.itemName = "صنف شراء كسري";
            item.baseUnitId = piece.unitId;
            item.quantity = 0;
            item.quantityScaled = 0;
            item.currencyCode = MoneyCurrency.YER;
            item.sellingPrice = 20;
            database.inventoryDao().insertItem(item);
            UnitConversion conversion = new UnitConversion();
            conversion.conversionId = "fraction-purchase-conversion";
            conversion.itemId = item.itemId;
            conversion.unitId = carton.unitId;
            conversion.baseUnitsPerUnit = 12;
            conversion.baseUnitsPerUnitScaled = 12_000_000L;
            database.erpDao().insertUnitConversion(conversion);

            Invoice purchase = new PurchaseService(database).postPurchase(supplier.partnerId,
                    Collections.singletonList(new PurchaseService.PurchaseLine(item.itemId,
                            new java.math.BigDecimal("0.5"), carton.unitId, 120)),
                    12, 0, MoneyCurrency.YER, "fraction-purchase-key");
            InvoiceLine line = database.erpDao().getInvoiceLines(purchase.invoiceId).get(0);
            InventoryItem stored = database.inventoryDao().getItem(item.itemId);
            assertEquals(500_000L, line.enteredQuantityScaled);
            assertEquals(12_000_000L, line.conversionFactorScaled);
            assertEquals(6_000_000L, line.baseQuantityScaled);
            assertEquals(72L, line.lineTotal);
            assertEquals(6_000_000L, stored.quantityScaled);
            assertEquals(12L, stored.purchasePriceAverage);
            assertBalancedJournal(database, purchase.journalEntryId);
        } finally {
            database.close();
        }
    }

    @Test
    public void archivedCustomAccountIsHiddenAndRestoredWithoutDeletingJournalHistory() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            Account account = new Account();
            account.accountId = "custom-archived-account";
            account.accountName = "حساب أرشفة تجريبي";
            account.accountType = "ASSET";
            database.accountDao().insertAccount(account);
            assertTrue(database.accountDao().getAllAccounts().stream()
                    .anyMatch(value -> account.accountId.equals(value.accountId)));

            AccountCatalogService service = new AccountCatalogService(database);
            service.archiveAccount(account.accountId, "إيقاف حساب اختباري");
            assertFalse(database.accountDao().getAllAccounts().stream()
                    .anyMatch(value -> account.accountId.equals(value.accountId)));
            assertTrue(database.accountDao().getArchivedAccounts().stream()
                    .anyMatch(value -> account.accountId.equals(value.accountId)));
            service.restoreAccount(account.accountId, "إعادة الحساب للاستخدام");
            assertTrue(database.accountDao().getAllAccounts().stream()
                    .anyMatch(value -> account.accountId.equals(value.accountId)));
            assertTrue(database.accountDao().getArchivedAccounts().isEmpty());
        } finally {
            database.close();
        }
    }

    @Test
    public void pendingSaleDraftsPersistMultipleUnitLinesAcrossDatabaseReopen() {
        AppDatabase database = openDatabase();
        establishOwner(database);
        PendingSaleService service = new PendingSaleService(database);
        String draftId = service.saveDraft(null, "عميل مسودة", MoneyCurrency.SAR,
                Arrays.asList(
                        new SaleService.SaleLine("draft-item-a",
                                new java.math.BigDecimal("0.25"), "draft-carton"),
                        new SaleService.SaleLine("draft-item-b",
                                new java.math.BigDecimal("1.5"), null)));
        database.close();

        database = openDatabase();
        try {
            List<PendingSaleService.PendingSaleDraft> drafts =
                    new PendingSaleService(database).getDrafts();
            assertEquals(1, drafts.size());
            assertEquals(draftId, drafts.get(0).draftId);
            assertEquals(MoneyCurrency.SAR, drafts.get(0).currencyCode);
            assertEquals(2, drafts.get(0).lines.size());
            assertEquals(250_000L, drafts.get(0).lines.get(0).quantityScaled);
            assertEquals("draft-carton", drafts.get(0).lines.get(0).selectedUnitId);
            assertEquals(1_500_000L, drafts.get(0).lines.get(1).quantityScaled);
            new PendingSaleService(database).deleteDraft(draftId);
            assertTrue(new PendingSaleService(database).getDrafts().isEmpty());
        } finally {
            database.close();
        }
    }

    @Test
    public void oneReceiptAllocatesAcrossInvoicesAndReversesAtomically() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            CashBox cashBox = AccountingAccounts.cashBox(
                    database, MoneyCurrency.YER, System.currentTimeMillis());
            WorkShift shift = new WorkShiftService(database).openShift(cashBox.cashBoxId, 0);
            BusinessPartner customer = createPartner(database, "multi-allocation-customer",
                    BusinessPartner.TYPE_CUSTOMER);
            Invoice first = new Invoice();
            first.invoiceId = "multi-allocation-invoice-a";
            first.idempotencyKey = "multi-allocation-a-key";
            first.requestFingerprint = "multi-allocation-a";
            first.type = "SALE_CREDIT";
            first.partnerId = customer.partnerId;
            first.issuedAt = System.currentTimeMillis();
            first.currencyCode = MoneyCurrency.YER;
            first.total = 100;
            first.status = "POSTED";
            database.erpDao().insertInvoice(first);
            Invoice second = new Invoice();
            second.invoiceId = "multi-allocation-invoice-b";
            second.idempotencyKey = "multi-allocation-b-key";
            second.requestFingerprint = "multi-allocation-b";
            second.type = "SALE_CREDIT";
            second.partnerId = customer.partnerId;
            second.issuedAt = System.currentTimeMillis();
            second.currencyCode = MoneyCurrency.YER;
            second.total = 150;
            second.status = "POSTED";
            database.erpDao().insertInvoice(second);

            PaymentService service = new PaymentService(database);
            Payment receipt = service.postCustomerReceiptAcrossInvoices(customer.partnerId,
                    Arrays.asList(
                            new PaymentService.InvoiceAllocation(first.invoiceId, 40),
                            new PaymentService.InvoiceAllocation(second.invoiceId, 60)),
                    MoneyCurrency.YER, "multi-allocation-receipt");
            assertNull(receipt.invoiceId);
            assertEquals(100L, receipt.amount);
            assertEquals(40L, database.erpDao().getInvoice(first.invoiceId).paid);
            assertEquals(60L, database.erpDao().getInvoice(second.invoiceId).paid);
            assertEquals(100L, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertEquals(shift.shiftId,
                    database.accountDao().getJournalEntry(receipt.journalEntryId).shiftId);
            assertEquals(shift.shiftId, database.erpDao().getCashMovementByReference(
                    "RECEIPT", receipt.paymentId).shiftId);
            assertBalancedJournal(database, receipt.journalEntryId);

            Payment reversal = service.reversePayment(receipt.paymentId,
                    "تصحيح سند موزع على فاتورتين");
            assertEquals(0L, database.erpDao().getInvoice(first.invoiceId).paid);
            assertEquals(0L, database.erpDao().getInvoice(second.invoiceId).paid);
            assertEquals(0L, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertEquals(shift.shiftId,
                    database.accountDao().getJournalEntry(reversal.journalEntryId).shiftId);
            assertEquals(shift.shiftId, database.erpDao().getCashMovementByReference(
                    "PAYMENT_REVERSAL", reversal.paymentId).shiftId);
            assertBalancedJournal(database, reversal.journalEntryId);
            assertEquals(reversal.paymentId, service.reversePayment(receipt.paymentId,
                    "إعادة محاولة عكس").paymentId);
        } finally {
            database.close();
        }
    }

    @Test
    public void sarExchangeRatesAreEffectiveDatedAndInvoiceSnapshotsNeverRevalue() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            ExchangeRateService service = new ExchangeRateService(database);
            long firstAt = System.currentTimeMillis() - 10_000;
            long secondAt = firstAt + 2_000;
            service.setSarToYerRate(new java.math.BigDecimal("550.25"),
                    firstAt, "سعر بداية الفترة");
            service.snapshotInvoice("fx-historical-invoice", MoneyCurrency.SAR,
                    firstAt + 500);
            service.setSarToYerRate(new java.math.BigDecimal("600"),
                    secondAt, "تحديث السعر");
            ExchangeRateService.RateSnapshot before = service.rateAt(
                    MoneyCurrency.SAR, firstAt + 1_000);
            ExchangeRateService.RateSnapshot after = service.rateAt(
                    MoneyCurrency.SAR, secondAt + 1_000);
            ExchangeRateService.RateSnapshot snapshot =
                    service.invoiceSnapshot("fx-historical-invoice");
            assertEquals(550_250_000L, before.rateScaled);
            assertEquals(600_000_000L, after.rateScaled);
            assertEquals(550_250_000L, snapshot.rateScaled);
            assertEquals(1101L, service.convert(2, MoneyCurrency.SAR,
                    MoneyCurrency.YER, firstAt + 1_000));
            assertEquals(2L, service.convert(1101, MoneyCurrency.YER,
                    MoneyCurrency.SAR, firstAt + 1_000));
            service.copyInvoiceSnapshot("fx-historical-invoice",
                    "fx-historical-return", MoneyCurrency.SAR, secondAt + 500);
            assertEquals(550_250_000L,
                    service.invoiceSnapshot("fx-historical-return").rateScaled);
        } finally {
            database.close();
        }
    }

    @Test
    public void lowStockAlertUsesScaledQuantityAndIgnoresDisabledItems() {
        AppDatabase database = openDatabase();
        try {
            InventoryItem low = new InventoryItem(); low.itemId = "low-stock-scaled";
            low.itemName = "قارب النفاد"; low.baseUnitId = "piece"; low.quantity = 1;
            low.quantityScaled = 1_500_000L; low.minStockAlert = 2; database.inventoryDao().insertItem(low);
            InventoryItem healthy = new InventoryItem(); healthy.itemId = "healthy-stock-scaled";
            healthy.itemName = "مخزون كاف"; healthy.baseUnitId = "piece"; healthy.quantity = 4;
            healthy.quantityScaled = 4_000_000L; healthy.minStockAlert = 2; database.inventoryDao().insertItem(healthy);
            InventoryItem noThreshold = new InventoryItem(); noThreshold.itemId = "no-stock-threshold";
            noThreshold.itemName = "دون حد تنبيه"; noThreshold.baseUnitId = "piece";
            noThreshold.quantityScaled = 0; noThreshold.minStockAlert = 0; database.inventoryDao().insertItem(noThreshold);
            InventoryItem archived = new InventoryItem(); archived.itemId = "archived-low-stock";
            archived.itemName = "موقوف"; archived.baseUnitId = "piece"; archived.quantityScaled = 0;
            archived.minStockAlert = 2; archived.isActive = false; database.inventoryDao().insertItem(archived);
            List<InventoryItem> alerts = database.inventoryDao().getLowStockItems();
            assertEquals(1, alerts.size()); assertEquals(low.itemId, alerts.get(0).itemId);
        } finally { database.close(); }
    }
    @Test
    public void lowStockAlertHandlesVeryLargeThresholdWithoutSqliteOverflow() {
        AppDatabase database = openDatabase();
        try {
            InventoryItem item = new InventoryItem();
            item.itemId = "large-threshold-stock";
            item.itemName = "حد تنبيه كبير";
            item.baseUnitId = "piece";
            item.quantityScaled = Long.MAX_VALUE - 1;
            item.minStockAlert = Long.MAX_VALUE;
            database.inventoryDao().insertItem(item);
            List<InventoryItem> alerts = database.inventoryDao().getLowStockItems();
            assertEquals(1, alerts.size());
            assertEquals(item.itemId, alerts.get(0).itemId);
        } finally {
            database.close();
        }
    }

    @Test
    public void convertedFractionalSaleThroughAdditionalBarcodeConsumesExactStockAndKeepsSnapshot() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            database.getOpenHelper().getWritableDatabase().execSQL(
                    "INSERT INTO units (unitId, unitName) VALUES (?, ?)",
                    new Object[]{"stock-base-piece", "حبة"});
            database.getOpenHelper().getWritableDatabase().execSQL(
                    "INSERT INTO units (unitId, unitName) VALUES (?, ?)",
                    new Object[]{"stock-carton", "كرتون"});

            InventoryItem item = new InventoryItem();
            item.itemId = "stock-converted-fractional-item";
            item.itemName = "صنف مخزون كسري";
            item.barcode = "STOCK-PRIMARY";
            item.baseUnitId = "stock-base-piece";
            item.quantity = 3;
            item.quantityScaled = 3_500_000L;
            item.purchasePriceAverage = 20;
            item.sellingPrice = 100;
            item.currencyCode = MoneyCurrency.YER;
            database.inventoryDao().insertItem(item);

            ItemBarcode extraBarcode = new ItemBarcode();
            extraBarcode.barcodeId = "stock-extra-barcode-id";
            extraBarcode.itemId = item.itemId;
            extraBarcode.barcode = "STOCK-EXTRA";
            extraBarcode.createdAt = System.currentTimeMillis();
            database.inventoryDao().insertBarcode(extraBarcode);
            assertEquals(item.itemId,
                    database.inventoryDao().getItemByBarcode("STOCK-EXTRA").itemId);

            UnitConversion conversion = new UnitConversion();
            conversion.conversionId = "stock-carton-conversion";
            conversion.itemId = item.itemId;
            conversion.unitId = "stock-carton";
            conversion.baseUnitsPerUnit = 10;
            conversion.baseUnitsPerUnitScaled = 10_000_000L;
            database.erpDao().insertUnitConversion(conversion);

            boolean excessRejected = false;
            try {
                new SaleService(database).postSaleFullyPaid(Collections.singletonList(
                        new SaleService.SaleLine(item.itemId,
                                new java.math.BigDecimal("0.350001"), "stock-carton")),
                        MoneyCurrency.YER, "stock-excess-before-exact");
            } catch (IllegalStateException expected) {
                excessRejected = true;
            }
            assertTrue(excessRejected);
            assertEquals(3_500_000L,
                    database.inventoryDao().getItem(item.itemId).quantityScaled);
            assertEquals(0, countRows(database, "invoices"));
            assertEquals(0, countRows(database, "stock_movements"));
            assertEquals(0, countRows(database, "journal_entries"));

            boolean zeroRejected = false;
            try {
                new SaleService.SaleLine(item.itemId,
                        new java.math.BigDecimal("0"), "stock-base-piece");
            } catch (IllegalArgumentException expected) {
                zeroRejected = true;
            }
            assertTrue(zeroRejected);
            boolean negativeRejected = false;
            try {
                new SaleService.SaleLine(item.itemId,
                        new java.math.BigDecimal("-0.1"), "stock-base-piece");
            } catch (IllegalArgumentException expected) {
                negativeRejected = true;
            }
            assertTrue(negativeRejected);

            Invoice sale = new SaleService(database).postSaleFullyPaid(Arrays.asList(
                    new SaleService.SaleLine(item.itemId,
                            new java.math.BigDecimal("0.25"), "stock-carton"),
                    new SaleService.SaleLine(item.itemId,
                            new java.math.BigDecimal("1"), "stock-base-piece")),
                    MoneyCurrency.YER, "stock-exact-available");
            List<InvoiceLine> soldLines = database.erpDao().getInvoiceLines(sale.invoiceId);
            assertEquals(2, soldLines.size());
            assertEquals(10_000_000L, soldLines.get(0).conversionFactorScaled);
            assertEquals(2_500_000L, soldLines.get(0).baseQuantityScaled);
            assertEquals(1_000_000L, soldLines.get(1).baseQuantityScaled);
            assertEquals(0L,
                    database.inventoryDao().getItem(item.itemId).quantityScaled);
            assertBalancedJournal(database, sale.journalEntryId);

            UnitConversion changed = database.inventoryDao().getUnitConversionForManagement(
                    item.itemId, "stock-carton");
            changed.baseUnitsPerUnit = 20;
            changed.baseUnitsPerUnitScaled = 20_000_000L;
            assertEquals(1, database.inventoryDao().updateUnitConversion(changed));
            assertEquals(20_000_000L, database.inventoryDao()
                    .getUnitConversion(item.itemId, "stock-carton").baseUnitsPerUnitScaled);
            assertEquals(10_000_000L, database.erpDao().getInvoiceLines(sale.invoiceId)
                    .get(0).conversionFactorScaled);

            boolean soldOutRejected = false;
            try {
                new SaleService(database).postSaleFullyPaid(Collections.singletonList(
                        new SaleService.SaleLine(item.itemId,
                                new java.math.BigDecimal("0.000001"), "stock-base-piece")),
                        MoneyCurrency.YER, "stock-sold-out-retry");
            } catch (IllegalStateException expected) {
                soldOutRejected = true;
            }
            assertTrue(soldOutRejected);
            assertEquals(1, countRows(database, "invoices"));
            assertEquals(0L,
                    database.inventoryDao().getItem(item.itemId).quantityScaled);
        } finally {
            database.close();
        }
    }

    @Test
    public void settlementDiscountIsNeverAppliedToPartialCustomerOrSupplierPaymentsAndRetriesOnce() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            new CashOpeningService(database).postOpeningCash(
                    5_000, MoneyCurrency.YER, "discount-guard-opening-cash");
            insertInventoryItem(database, "discount-guard-customer-item", 3, 100, 1_000);
            Invoice customerSale = new SaleService(database).postSale(
                    "discount-guard-customer-item", 1, true, "عميل دفعة جزئية",
                    "discount-guard-customer-sale");
            PaymentService service = new PaymentService(database);
            service.setSettlementDiscountEnabled(true);

            Payment partialReceipt = service.postCustomerReceipt(
                    customerSale.invoiceId, 100, "discount-guard-partial-receipt");
            assertEquals(0L, partialReceipt.discount);
            assertEquals(100L, partialReceipt.amount);
            assertEquals(100L, database.erpDao().getInvoice(customerSale.invoiceId).paid);
            Payment repeatedReceipt = service.postCustomerReceipt(
                    customerSale.invoiceId, 100, "discount-guard-partial-receipt");
            assertEquals(partialReceipt.paymentId, repeatedReceipt.paymentId);
            assertEquals(1, countRows(database, "payments"));

            BusinessPartner supplier = createPartner(database, "discount-guard-supplier",
                    BusinessPartner.TYPE_SUPPLIER);
            insertInventoryItem(database, "discount-guard-supplier-item", 0, 100, 1_000);
            Invoice purchase = new PurchaseService(database).postPurchase(
                    supplier.partnerId,
                    Collections.singletonList(new PurchaseService.PurchaseLine(
                            "discount-guard-supplier-item", 2, 500)),
                    0, 0, MoneyCurrency.YER, "discount-guard-supplier-purchase");
            assertEquals(1_000L, purchase.total);

            Payment supplierPayment = service.postSupplierPayment(
                    purchase.invoiceId, 975, "discount-guard-supplier-payment");
            assertEquals(0L, supplierPayment.discount);
            assertEquals(975L, supplierPayment.amount);
            assertEquals(975L, database.erpDao().getInvoice(purchase.invoiceId).paid);
            Payment repeatedSupplierPayment = service.postSupplierPayment(
                    purchase.invoiceId, 975, "discount-guard-supplier-payment");
            assertEquals(supplierPayment.paymentId, repeatedSupplierPayment.paymentId);
            assertEquals(2, countRows(database, "payments"));
            assertBalancedJournal(database, partialReceipt.journalEntryId);
            assertBalancedJournal(database, supplierPayment.journalEntryId);
        } finally {
            database.close();
        }
    }

    @Test
    public void settlementDiscountIsExcludedFromPartialCustomerReceiptsAndSupplierPayments() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            new CashOpeningService(database).postOpeningCash(
                    500, MoneyCurrency.YER, "discount-exclusion-opening-cash");
            insertInventoryItem(database, "discount-exclusion-item", 3, 40, 100);
            PaymentService service = new PaymentService(database);
            service.setSettlementDiscountEnabled(true);

            Invoice customerSale = new SaleService(database).postSale(
                    "discount-exclusion-item", 1, true, "عميل دفعة جزئية",
                    "discount-exclusion-customer-sale");
            Payment partialReceipt = service.postCustomerReceipt(
                    customerSale.invoiceId, 25, "discount-exclusion-partial-receipt");
            assertEquals(0L, partialReceipt.discount);
            assertEquals(25L, database.erpDao().getInvoice(customerSale.invoiceId).paid);
            assertEquals(0L, service.previewCustomerSettlementDiscount(
                    customerSale.invoiceId, 73L));

            BusinessPartner supplier = createPartner(database,
                    "discount-exclusion-supplier", BusinessPartner.TYPE_SUPPLIER);
            Invoice purchase = new PurchaseService(database).postPurchase(
                    supplier.partnerId,
                    Collections.singletonList(new PurchaseService.PurchaseLine(
                            "discount-exclusion-item", 1, 100)),
                    0, 0, MoneyCurrency.YER, "discount-exclusion-purchase");
            assertEquals(0L, service.previewCustomerSettlementDiscount(purchase.invoiceId, 98L));
            Payment supplierPayment = service.postSupplierPayment(
                    purchase.invoiceId, 100L, "discount-exclusion-supplier-payment");
            assertEquals(0L, supplierPayment.discount);
            assertEquals(100L, database.erpDao().getInvoice(purchase.invoiceId).paid);
            assertBalancedJournal(database, supplierPayment.journalEntryId);
        } finally {
            database.close();
        }
    }

    @Test
    public void postingCorrectionReturnIsAuditedIdempotentAndRestrictedToManagers() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            insertInventoryItem(database, "posting-correction-return-item", 2, 7, 13);
            Invoice sale = new SaleService(database).postSaleFullyPaid(
                    Collections.singletonList(new SaleService.SaleLine(
                            "posting-correction-return-item", 2)),
                    MoneyCurrency.YER, "posting-correction-return-sale");
            InvoiceLine soldLine = database.erpDao().getInvoiceLines(sale.invoiceId).get(0);
            Invoice returned = new ReturnService(database).returnSale(sale.invoiceId,
                    Collections.singletonList(new ReturnService.ReturnLine(
                            soldLine.lineId, 2, true)), "posting-correction-return-source");
            long stockBeforeCorrection = database.inventoryDao()
                    .getItem("posting-correction-return-item").quantityScaled;
            long cashBeforeCorrection = database.erpDao().getCashBalance(MoneyCurrency.YER);
            long returnedAmountBeforeCorrection =
                    database.erpDao().getInvoice(sale.invoiceId).returnedAmount;
            int auditBeforeCorrection = countRows(database, "audit_events");

            PostingCorrectionService service = new PostingCorrectionService(database);
            Invoice reversal = service.reverseReturn(returned.invoiceId,
                    "تصحيح مرتجع مسجل بالخطأ", "posting-correction-return-key");
            assertEquals(2_000_000L, stockBeforeCorrection);
            assertEquals(0L, cashBeforeCorrection);
            assertEquals(sale.total, returnedAmountBeforeCorrection);
            assertEquals(0L, database.inventoryDao()
                    .getItem("posting-correction-return-item").quantityScaled);
            assertEquals(sale.total, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertEquals(0L, database.erpDao().getInvoice(sale.invoiceId).returnedAmount);
            assertEquals(auditBeforeCorrection + 2, countRows(database, "audit_events"));
            JournalEntry correctionEntry = database.accountDao()
                    .getJournalEntry(reversal.journalEntryId);
            assertTrue(correctionEntry.isPosted);
            assertEquals("RETURN_REVERSAL", correctionEntry.sourceType);
            assertEquals(returned.invoiceId, correctionEntry.sourceId);
            assertBalancedJournal(database, reversal.journalEntryId);
            PostingCorrectionRecord record = database.postingCorrectionDao()
                    .findByOriginal("INVOICE", returned.invoiceId);
            assertNotNull(record);
            assertEquals(PostingCorrectionRecord.STATUS_REVERSED, record.status);
            assertEquals(reversal.invoiceId, record.reversalDocumentId);
            assertEquals("posting-correction-return-key", record.idempotencyKey);
            assertEquals(reversal.invoiceId, service.reverseReturn(returned.invoiceId,
                    "تصحيح مرتجع مسجل بالخطأ", "posting-correction-return-key").invoiceId);

            boolean secondKeyRejected = false;
            try {
                service.reverseReturn(returned.invoiceId, "سبب آخر",
                        "posting-correction-return-second-key");
            } catch (IllegalStateException expected) {
                secondKeyRejected = true;
            }
            assertTrue(secondKeyRejected);
            assertEquals(1, countRows(database, "posting_corrections"));
            assertEquals(1, countRows(database, "return_reversals"));
            assertEquals(0, database.accountDao().countUnbalancedPostedJournalEntries());
        } finally {
            database.close();
        }
    }

    @Test
    public void postingCorrectionKeepsOrdinarySaleLockedUntilAllDependenciesAreCovered() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            insertInventoryItem(database, "posting-correction-ordinary-sale-item", 2, 7, 13);
            Invoice sale = new SaleService(database).postSaleFullyPaid(
                    Collections.singletonList(new SaleService.SaleLine(
                            "posting-correction-ordinary-sale-item", 1)),
                    MoneyCurrency.YER, "posting-correction-ordinary-sale");
            long stockBefore = database.inventoryDao()
                    .getItem("posting-correction-ordinary-sale-item").quantityScaled;
            long cashBefore = database.erpDao().getCashBalance(MoneyCurrency.YER);
            int invoicesBefore = countRows(database, "invoices");
            int entriesBefore = countRows(database, "journal_entries");

            boolean blocked = false;
            try {
                new PostingCorrectionService(database).reverseReturn(sale.invoiceId,
                        "محاولة عكس فاتورة بيع عادية", "posting-correction-ordinary-sale-key");
            } catch (IllegalStateException expected) {
                blocked = true;
            }

            assertTrue("Ordinary sales stay locked until their full dependency reversal is tested",
                    blocked);
            assertEquals("POSTED", database.erpDao().getInvoice(sale.invoiceId).status);
            assertEquals(stockBefore, database.inventoryDao()
                    .getItem("posting-correction-ordinary-sale-item").quantityScaled);
            assertEquals(cashBefore, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertEquals(invoicesBefore, countRows(database, "invoices"));
            assertEquals(entriesBefore, countRows(database, "journal_entries"));
            assertEquals(0, countRows(database, "posting_corrections"));
        } finally {
            database.close();
        }
    }

    @Test
    public void accountantCannotExecutePostingCorrectionEvenThoughReviewIsAllowed() throws Exception {
        AppDatabase database = openDatabase();
        try {
            AppUser accountant = new AppUser();
            accountant.userId = "correction-execute-accountant";
            accountant.username = "correction-execute-accountant";
            accountant.role = AppUser.ROLE_ACCOUNTANT;
            accountant.createdAt = System.currentTimeMillis();
            database.erpDao().insertAppUser(accountant);
            SessionManager.establish(accountant.userId);
            boolean denied = false;
            try {
                new PostingCorrectionService(database).reverseReturn(
                        "not-a-real-invoice", "سبب اختبار الصلاحية", "permission-test-key");
            } catch (SecurityException expected) {
                denied = true;
            }
            assertTrue(denied);

            JSONObject bridgeResponse = new JSONObject(new AccountingWebViewBridge(database, null)
                    .reverseReturn("not-a-real-invoice", "سبب اختبار الجسر", "bridge-permission-test-key"));
            assertFalse(bridgeResponse.getBoolean("ok"));
            assertEquals("PERMISSION_DENIED", bridgeResponse.getString("errorCode"));
            assertEquals(0, countRows(database, "return_reversals"));
            assertEquals(0, countRows(database, "posting_corrections"));
        } finally {
            database.close();
        }
    }

    @Test
    public void postingCorrectionRollsBackReturnReversalWhenCorrectionAuditInsertFails() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            insertInventoryItem(database, "posting-correction-atomic-item", 2, 7, 13);
            Invoice sale = new SaleService(database).postSaleFullyPaid(
                    Collections.singletonList(new SaleService.SaleLine(
                            "posting-correction-atomic-item", 2)),
                    MoneyCurrency.YER, "posting-correction-atomic-sale");
            InvoiceLine soldLine = database.erpDao().getInvoiceLines(sale.invoiceId).get(0);
            Invoice returned = new ReturnService(database).returnSale(sale.invoiceId,
                    Collections.singletonList(new ReturnService.ReturnLine(
                            soldLine.lineId, 2, true)), "posting-correction-atomic-return");

            int invoicesBefore = countRows(database, "invoices");
            int entriesBefore = countRows(database, "journal_entries");
            int linesBefore = countRows(database, "journal_lines");
            int stockBefore = countRows(database, "stock_movements");
            int cashBefore = countRows(database, "cash_movements");
            int auditBefore = countRows(database, "audit_events");
            int outboxBefore = countRows(database, "outbox_events");
            long cashBalanceBefore = database.erpDao().getCashBalance(MoneyCurrency.YER);
            long stockQuantityBefore = database.inventoryDao()
                    .getItem("posting-correction-atomic-item").quantityScaled;
            long returnedAmountBefore = database.erpDao().getInvoice(sale.invoiceId).returnedAmount;

            database.getOpenHelper().getWritableDatabase().execSQL(
                    "CREATE TRIGGER fail_posting_correction_insert "
                            + "BEFORE INSERT ON posting_corrections "
                            + "BEGIN SELECT RAISE(ABORT, 'forced correction audit failure'); END");

            boolean failed = false;
            try {
                new PostingCorrectionService(database).reverseReturn(returned.invoiceId,
                        "اختبار التراجع الذري", "posting-correction-atomic-key");
            } catch (RuntimeException expected) {
                failed = true;
            }
            assertTrue("A forced correction-ledger failure must abort the operation", failed);

            assertEquals(invoicesBefore, countRows(database, "invoices"));
            assertEquals(entriesBefore, countRows(database, "journal_entries"));
            assertEquals(linesBefore, countRows(database, "journal_lines"));
            assertEquals(stockBefore, countRows(database, "stock_movements"));
            assertEquals(cashBefore, countRows(database, "cash_movements"));
            assertEquals(auditBefore, countRows(database, "audit_events"));
            assertEquals(outboxBefore, countRows(database, "outbox_events"));
            assertEquals(0, countRows(database, "return_reversals"));
            assertEquals(0, countRows(database, "posting_corrections"));
            assertEquals(cashBalanceBefore,
                    database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertEquals(stockQuantityBefore, database.inventoryDao()
                    .getItem("posting-correction-atomic-item").quantityScaled);
            assertEquals(returnedAmountBefore,
                    database.erpDao().getInvoice(sale.invoiceId).returnedAmount);
        } finally {
            database.close();
        }
    }

    @Test
    public void returnReversalRestoresStockCashReceivableAndPostsBalancedInverseJournal() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            insertInventoryItem(database, "return-reversal-success-item", 3, 4, 10);
            Invoice sale = new SaleService(database).postSaleFullyPaid(
                    Collections.singletonList(new SaleService.SaleLine(
                            "return-reversal-success-item", 3)),
                    MoneyCurrency.YER, "return-reversal-success-sale");
            InvoiceLine soldLine = database.erpDao().getInvoiceLines(sale.invoiceId).get(0);
            Invoice returned = new ReturnService(database).returnSale(sale.invoiceId,
                    Collections.singletonList(new ReturnService.ReturnLine(
                            soldLine.lineId, 3, true)), "return-reversal-success-return");
            assertEquals(0L, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertEquals(3_000_000L,
                    database.inventoryDao().getItem("return-reversal-success-item").quantityScaled);

            Invoice reversal = new ReturnReversalService(database).reverse(
                    returned.invoiceId, "إلغاء المرتجع بالخطأ", "return-reversal-success-key");

            assertEquals("SALE_RETURN_REVERSAL", reversal.type);
            assertEquals(returned.invoiceId, reversal.originalInvoiceId);
            assertEquals(sale.total, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertEquals(0L, database.inventoryDao()
                    .getItem("return-reversal-success-item").quantityScaled);
            assertEquals(4L, database.inventoryDao()
                    .getItem("return-reversal-success-item").purchasePriceAverage);
            assertEquals(0L, database.erpDao().getInvoice(sale.invoiceId).returnedAmount);
            assertEquals(1, countRows(database, "return_reversals"));
            assertBalancedJournal(database, returned.journalEntryId);
            assertBalancedJournal(database, reversal.journalEntryId);
            JournalEntry reversalEntry = database.accountDao()
                    .getJournalEntry(reversal.journalEntryId);
            assertTrue(reversalEntry.isPosted);
            assertEquals("RETURN_REVERSAL", reversalEntry.sourceType);
            assertEquals(returned.invoiceId, reversalEntry.sourceId);
            assertEquals(returned.invoiceId, reversalEntry.referenceNumber);
        } finally {
            database.close();
        }
    }

    @Test
    public void returnReversalIsIdempotentForSameKeyAndRejectsSecondKey() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            insertInventoryItem(database, "return-reversal-idempotent-item", 2, 5, 12);
            Invoice sale = new SaleService(database).postSaleFullyPaid(
                    Collections.singletonList(new SaleService.SaleLine(
                            "return-reversal-idempotent-item", 2)),
                    MoneyCurrency.YER, "return-reversal-idempotent-sale");
            InvoiceLine soldLine = database.erpDao().getInvoiceLines(sale.invoiceId).get(0);
            Invoice returned = new ReturnService(database).returnSale(sale.invoiceId,
                    Collections.singletonList(new ReturnService.ReturnLine(
                            soldLine.lineId, 2, true)), "return-reversal-idempotent-return");

            ReturnReversalService service = new ReturnReversalService(database);
            Invoice first = service.reverse(returned.invoiceId,
                    "سبب ثابت", "return-reversal-idempotent-key");
            Invoice retry = service.reverse(returned.invoiceId,
                    "سبب ثابت", "return-reversal-idempotent-key");
            assertEquals(first.invoiceId, retry.invoiceId);
            assertEquals(1, countRows(database, "return_reversals"));

            boolean differentKeyRejected = false;
            try {
                service.reverse(returned.invoiceId, "سبب آخر",
                        "return-reversal-second-key");
            } catch (IllegalStateException expected) {
                differentKeyRejected = true;
            }
            assertTrue(differentKeyRejected);
            assertEquals(1, countRows(database, "return_reversals"));
        } finally {
            database.close();
        }
    }

    @Test
    public void returnReversalRollsBackAllWritesWhenReversalRecordInsertFails() {
        AppDatabase database = openDatabase();
        try {
            establishOwner(database);
            insertInventoryItem(database, "return-reversal-rollback-item", 2, 6, 15);
            Invoice sale = new SaleService(database).postSaleFullyPaid(
                    Collections.singletonList(new SaleService.SaleLine(
                            "return-reversal-rollback-item", 2)),
                    MoneyCurrency.YER, "return-reversal-rollback-sale");
            InvoiceLine soldLine = database.erpDao().getInvoiceLines(sale.invoiceId).get(0);
            Invoice returned = new ReturnService(database).returnSale(sale.invoiceId,
                    Collections.singletonList(new ReturnService.ReturnLine(
                            soldLine.lineId, 2, true)), "return-reversal-rollback-return");

            long stockBefore = database.inventoryDao()
                    .getItem("return-reversal-rollback-item").quantityScaled;
            long averageBefore = database.inventoryDao()
                    .getItem("return-reversal-rollback-item").purchasePriceAverage;
            long cashBefore = database.erpDao().getCashBalance(MoneyCurrency.YER);
            long returnedAmountBefore = database.erpDao().getInvoice(sale.invoiceId).returnedAmount;
            int invoicesBefore = countRows(database, "invoices");
            int entriesBefore = countRows(database, "journal_entries");
            int movementsBefore = countRows(database, "stock_movements");
            int paymentsBefore = countRows(database, "payments");
            int cashMovementsBefore = countRows(database, "cash_movements");

            database.getOpenHelper().getWritableDatabase().execSQL(
                    "CREATE TRIGGER fail_return_reversal_insert BEFORE INSERT ON return_reversals "
                            + "BEGIN SELECT RAISE(ABORT, 'forced reversal rollback'); END");

            boolean failed = false;
            try {
                new ReturnReversalService(database).reverse(returned.invoiceId,
                        "اختبار التراجع الذري", "return-reversal-rollback-key");
            } catch (RuntimeException expected) {
                failed = true;
            }
            assertTrue(failed);
            assertEquals(stockBefore, database.inventoryDao()
                    .getItem("return-reversal-rollback-item").quantityScaled);
            assertEquals(averageBefore, database.inventoryDao()
                    .getItem("return-reversal-rollback-item").purchasePriceAverage);
            assertEquals(cashBefore, database.erpDao().getCashBalance(MoneyCurrency.YER));
            assertEquals(returnedAmountBefore,
                    database.erpDao().getInvoice(sale.invoiceId).returnedAmount);
            assertEquals(invoicesBefore, countRows(database, "invoices"));
            assertEquals(entriesBefore, countRows(database, "journal_entries"));
            assertEquals(movementsBefore, countRows(database, "stock_movements"));
            assertEquals(paymentsBefore, countRows(database, "payments"));
            assertEquals(cashMovementsBefore, countRows(database, "cash_movements"));
            assertEquals(0, countRows(database, "return_reversals"));
        } finally {
            database.close();
        }
    }


    @Test
    public void migrationThirteenToFourteenAddsOutboxWithoutChangingHistoricalRows()
            throws IOException, java.security.GeneralSecurityException {
        createVersionThirteenDatabase();
        SQLiteDatabase legacy = SQLiteDatabase.openDatabase(
                context.getDatabasePath(MIGRATION_DATABASE).getPath(), null,
                SQLiteDatabase.OPEN_READWRITE);
        legacy.execSQL("INSERT INTO app_users "
                + "(userId, username, role, isActive, createdAt) "
                + "VALUES ('migration-13-user', 'migration-13-user', 'OWNER', 1, 100)");
        legacy.execSQL("INSERT INTO cash_boxes "
                + "(cashBoxId, name, currencyCode, isActive, createdAt) "
                + "VALUES ('migration-13-cash', 'Migration cash', 'YER', 1, 100)");
        legacy.execSQL("INSERT INTO work_shifts "
                + "(shiftId, userId, cashBoxId, openedAt, openingCash, status) "
                + "VALUES ('migration-13-shift', 'migration-13-user', "
                + "'migration-13-cash', 100, 500, 'OPEN')");
        legacy.execSQL("INSERT INTO cash_movements "
                + "(movementId, cashBoxId, referenceType, referenceId, amount, createdAt, shiftId) "
                + "VALUES ('migration-13-cash-movement', 'migration-13-cash', "
                + "'LEGACY', 'legacy-cash', 125, 110, NULL)");
        legacy.execSQL("INSERT INTO journal_entries "
                + "(entryId, date, description, referenceType, referenceId, sourceType, "
                + "sourceId, referenceNumber, totalDebit, totalCredit, isPosted, shiftId) "
                + "VALUES ('migration-13-journal', '2026-12-30', 'Legacy journal', "
                + "'LEGACY', 'legacy-journal', 'LEGACY', 'legacy-source', "
                + "'LEGACY-13', 125, 125, 0, NULL)");
        legacy.close();

        AppDatabase migrated = AppDatabase.open(context, MIGRATION_DATABASE);
        try {
            SupportSQLiteDatabase database = migrated.getOpenHelper().getWritableDatabase();
            assertEquals(15, database.getVersion());
            assertEquals(1, countRows(migrated, "cash_movements"));
            assertEquals(1, countRows(migrated, "journal_entries"));
            try (Cursor historical = database.query(
                    "SELECT shiftId FROM cash_movements WHERE movementId = 'migration-13-cash-movement'")) {
                assertTrue(historical.moveToFirst());
                assertTrue(historical.isNull(0));
            }
            try (Cursor historical = database.query(
                    "SELECT shiftId FROM journal_entries WHERE entryId = 'migration-13-journal'")) {
                assertTrue(historical.moveToFirst());
                assertTrue(historical.isNull(0));
            }
            assertEquals(0, migrated.outboxDao().count());

            OutboxService service = new OutboxService(migrated);
            OutboxEvent first = service.enqueue("tenant-a", "branch-a", "device-a",
                    "INVOICE", "invoice-1", "INVOICE_POSTED", 1,
                    "idem-shared", "{\"total\":125}", 200);
            assertEquals(1L, first.sequence);
            assertEquals("PENDING", first.state);
            assertEquals(64, first.payloadHash.length());
            assertTrue(first.payload.startsWith("v1."));
            assertEquals("{\"total\":125}", new OutboxPayloadCipher(
                    OutboxPayloadKeyProviders.getDefault()).decrypt(first.payload,
                    first.tenantId, first.installationId, first.aggregateType,
                    first.idempotencyKey, first.sequence));

            OutboxEvent retry = service.enqueue("tenant-a", "branch-a", "device-a",
                    "INVOICE", "invoice-1", "INVOICE_POSTED", 1,
                    "idem-shared", "{\"total\":125}", 201);
            assertEquals(first.eventId, retry.eventId);
            assertEquals(first.payloadHash, retry.payloadHash);
            assertEquals(first.payload, retry.payload);
            assertEquals(1, migrated.outboxDao().count());

            boolean differentPayloadRejected = false;
            try {
                service.enqueue("tenant-a", "branch-a", "device-a",
                        "INVOICE", "invoice-1", "INVOICE_POSTED", 1,
                        "idem-shared", "{\"total\":126}", 202);
            } catch (IllegalStateException expected) {
                differentPayloadRejected = true;
            }
            assertTrue(differentPayloadRejected);
            assertEquals(1, migrated.outboxDao().count());

            OutboxEvent next = service.enqueue("tenant-a", "branch-a", "device-a",
                    "INVOICE", "invoice-1", "INVOICE_UPDATED", 1,
                    "idem-next", "{\"total\":130}", 203);
            assertEquals(2L, next.sequence);

            OutboxEvent otherTenant = service.enqueue("tenant-b", "branch-b", "device-b",
                    "INVOICE", "invoice-1", "INVOICE_POSTED", 1,
                    "idem-shared", "{\"total\":125}", 204);
            assertEquals(1L, otherTenant.sequence);
            assertEquals(3, migrated.outboxDao().count());
        } finally {
            migrated.close();
        }
    }

    @Test
    public void outboxIdentityIsRequiredAndExplicitlyConfigured() {
        AppDatabase database = openDatabase();
        try {
            database.erpDao().deleteSetting(TenantIdentityProvider.TENANT_KEY);
            boolean missingTenantRejected = false;
            try { TenantIdentityProvider.requireIdentity(database); }
            catch (IllegalArgumentException expected) { missingTenantRejected = true; }
            assertTrue(missingTenantRejected);
            database.erpDao().putSetting(TenantIdentityProvider.TENANT_KEY, "tenant-explicit");
            database.erpDao().deleteSetting(TenantIdentityProvider.INSTALLATION_KEY);
            boolean missingInstallationRejected = false;
            try { new OutboxService(database).enqueueWithinTransaction("INVOICE", "id-1",
                    "INVOICE_POSTED", 1, "missing-installation", "payload", 1); }
            catch (IllegalArgumentException expected) { missingInstallationRejected = true; }
            assertTrue(missingInstallationRejected);
            String installation = TenantIdentityProvider.initializeInstallation(
                    database, "tenant-explicit", null);
            assertNotNull(installation);
            assertEquals(installation, TenantIdentityProvider.requireIdentity(database).installationId);
        } finally { database.close(); }
    }

    @Test
    public void outboxParticipatesInCallerTransactionAndRejectsPayloadConflictAtomically() {
        AppDatabase database = openDatabase();
        try {
            OutboxService outbox = new OutboxService(database);
            OutboxEvent first = outbox.enqueueWithinTransaction("INVOICE", "atomic-invoice",
                    "INVOICE_POSTED", 1, "atomic-key", "payload-v1", 10);
            OutboxEvent retry = outbox.enqueueWithinTransaction("INVOICE", "atomic-invoice",
                    "INVOICE_POSTED", 1, "atomic-key", "payload-v1", 11);
            assertEquals(first.eventId, retry.eventId);
            assertEquals(1L, first.sequence);
            assertEquals(1, database.outboxDao().count());
            boolean rejected = false;
            try {
                database.runInTransaction(() -> {
                    database.erpDao().putSetting("test.atomic.rollback", "must-rollback");
                    outbox.enqueueWithinTransaction("INVOICE", "atomic-invoice",
                            "INVOICE_POSTED", 1, "atomic-key", "payload-v2", 12);
                });
            } catch (IllegalStateException expected) { rejected = true; }
            assertTrue(rejected);
            assertNull(database.erpDao().getSetting("test.atomic.rollback"));
            assertEquals(1, database.outboxDao().count());
            OutboxEvent next = outbox.enqueueWithinTransaction("INVOICE", "atomic-invoice",
                    "INVOICE_UPDATED", 1, "atomic-next", "payload-v3", 13);
            assertEquals(2L, next.sequence);
        } finally { database.close(); }
    }

    private void createVersionTwelveDatabase() throws IOException {
        SQLiteOpenHelper legacyDatabase = new SQLiteOpenHelper(context, MIGRATION_DATABASE, null, 12) {
            @Override
            public void onCreate(SQLiteDatabase database) {
                try (InputStream schemaStream = RoomPersistenceTest.class.getClassLoader()
                        .getResourceAsStream(
                                "com.esmaeil.groceryapp.AppDatabase/12.json")) {
                    if (schemaStream == null) {
                        throw new IOException("Room version 12 schema resource is missing");
                    }
                    ByteArrayOutputStream schemaBytes = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = schemaStream.read(buffer)) != -1) {
                        schemaBytes.write(buffer, 0, read);
                    }
                    JSONObject exported = new JSONObject(
                            new String(schemaBytes.toByteArray(), StandardCharsets.UTF_8));
                    JSONObject schema = exported.getJSONObject("database");
                    org.json.JSONArray entities = schema.getJSONArray("entities");
                    for (int index = 0; index < entities.length(); index++) {
                        JSONObject entity = entities.getJSONObject(index);
                        database.execSQL(entity.getString("createSql").replace(
                                "${TABLE_NAME}", entity.getString("tableName")));
                    }
                    for (int index = 0; index < entities.length(); index++) {
                        org.json.JSONArray indices = entities.getJSONObject(index)
                                .optJSONArray("indices");
                        if (indices == null) continue;
                        for (int indexInEntity = 0; indexInEntity < indices.length();
                             indexInEntity++) {
                            JSONObject entityIndex = indices.getJSONObject(indexInEntity);
                            database.execSQL(entityIndex.getString("createSql").replace(
                                    "${TABLE_NAME}", entities.getJSONObject(index)
                                            .getString("tableName")));
                        }
                    }
                    org.json.JSONArray setupQueries = schema.getJSONArray("setupQueries");
                    for (int index = 0; index < setupQueries.length(); index++) {
                        database.execSQL(setupQueries.getString(index));
                    }
                } catch (IOException | org.json.JSONException exception) {
                    throw new IllegalStateException("Could not create exported Room v12 schema",
                            exception);
                }
            }

            @Override
            public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
                throw new IllegalStateException("Unexpected legacy test database upgrade");
            }
        };
        legacyDatabase.getWritableDatabase();
        legacyDatabase.close();
    }



    private void createVersionThirteenDatabase() throws IOException {
        SQLiteOpenHelper legacyDatabase = new SQLiteOpenHelper(context, MIGRATION_DATABASE, null, 13) {
            @Override
            public void onCreate(SQLiteDatabase database) {
                try (InputStream schemaStream = RoomPersistenceTest.class.getClassLoader()
                        .getResourceAsStream(
                                "com.esmaeil.groceryapp.AppDatabase/13.json")) {
                    if (schemaStream == null) {
                        throw new IOException("Room version 13 schema resource is missing");
                    }
                    ByteArrayOutputStream schemaBytes = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = schemaStream.read(buffer)) != -1) {
                        schemaBytes.write(buffer, 0, read);
                    }
                    JSONObject exported = new JSONObject(
                            new String(schemaBytes.toByteArray(), StandardCharsets.UTF_8));
                    JSONObject schema = exported.getJSONObject("database");
                    org.json.JSONArray entities = schema.getJSONArray("entities");
                    for (int index = 0; index < entities.length(); index++) {
                        JSONObject entity = entities.getJSONObject(index);
                        database.execSQL(entity.getString("createSql").replace(
                                "${TABLE_NAME}", entity.getString("tableName")));
                    }
                    for (int index = 0; index < entities.length(); index++) {
                        org.json.JSONArray indices = entities.getJSONObject(index)
                                .optJSONArray("indices");
                        if (indices == null) continue;
                        for (int indexInEntity = 0; indexInEntity < indices.length();
                             indexInEntity++) {
                            JSONObject entityIndex = indices.getJSONObject(indexInEntity);
                            database.execSQL(entityIndex.getString("createSql").replace(
                                    "${TABLE_NAME}", entities.getJSONObject(index)
                                            .getString("tableName")));
                        }
                    }
                    org.json.JSONArray setupQueries = schema.getJSONArray("setupQueries");
                    for (int index = 0; index < setupQueries.length(); index++) {
                        database.execSQL(setupQueries.getString(index));
                    }
                } catch (IOException | org.json.JSONException exception) {
                    throw new IllegalStateException("Could not create exported Room v13 schema",
                            exception);
                }
            }

            @Override
            public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
                throw new IllegalStateException("Unexpected legacy test database upgrade");
            }
        };
        legacyDatabase.getWritableDatabase();
        legacyDatabase.close();
    }


}
