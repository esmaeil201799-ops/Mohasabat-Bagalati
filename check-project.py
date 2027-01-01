#!/usr/bin/env python3
from pathlib import Path
import json, re, sys, zipfile
root = Path(__file__).resolve().parent
html = root / 'app/src/main/assets/index.html'
assert html.is_file(), 'index.html missing'
s = html.read_text(encoding='utf-8')
assert 'محاسبة بقالتي' in s
assert 'function exportBackup()' in s, 'JSON backup export function missing'
assert 'function importBackup(event)' in s, 'JSON backup import function missing'
assert 'function mergeBackupRecords(existing, incoming)' in s, 'safe legacy merge missing'
for key in ('inventory', 'sales', 'expenses', 'debts', 'audit_log'):
    assert f'{key}: getData(' in s, f'{key} missing from JSON backup'
assert 'function recordSale' not in s and 'function recordExpense' not in s, 'legacy HTML must not post financial operations'
assert 'function addInventoryItem' not in s and 'function deleteInventoryItem' not in s, 'legacy HTML must not mutate live inventory'
assert 'getActiveCashBox' in s and 'getShiftSummary' in s, 'Room-backed workshift bridge UI missing'
assert 'localStorage.setItem' in s, 'owner-only legacy archive merge must remain available'

java_root = root / 'app/src/main/java'
java_sources = '\n'.join(path.read_text(encoding='utf-8') for path in java_root.rglob('*.java'))
database = (java_root / 'com/esmaeil/groceryapp/AppDatabase.java').read_text(encoding='utf-8')
main_activity = (java_root / 'com/esmaeil/groceryapp/MainActivity.java').read_text(encoding='utf-8')
sale_service = (java_root / 'com/esmaeil/groceryapp/SaleService.java').read_text(encoding='utf-8')
assert 'Room.databaseBuilder' in database, 'Room database builder missing'
assert 'AppDatabase.open' in main_activity, 'Main activity is not connected to Room'
assert 'fallbackToDestructiveMigration' not in database, 'destructive migration fallback is forbidden'
assert 'version = 15' in database and 'SCHEMA_VERSION = 15' in database and 'MIGRATION_8_9' in database and 'MIGRATION_9_10' in database and 'MIGRATION_10_11' in database and 'MIGRATION_11_12' in database and 'MIGRATION_12_13' in database and 'MIGRATION_13_14' in database and 'MIGRATION_14_15' in database, 'Room schema 15 migration chain missing'
schema_v14 = json.loads((root / 'app/schemas/com.esmaeil.groceryapp.AppDatabase/14.json').read_text(encoding='utf-8'))['database']
assert schema_v14['version'] == 14 and schema_v14['identityHash'] == 'd271224f312d7616b878c3fbc6b31272', 'Room v14 historical schema identity changed'
schema_v15_path = root / 'app/schemas/com.esmaeil.groceryapp.AppDatabase/15.json'
assert schema_v15_path.is_file(), 'Generated Room v15 schema missing'
schema_v15 = json.loads(schema_v15_path.read_text(encoding='utf-8'))['database']
assert schema_v15['version'] == 15 and schema_v15['identityHash'] == 'b86785618709c5e8bf33e7afce28775b' and any(entity['tableName'] == 'posting_corrections' for entity in schema_v15['entities']), 'Room v15 correction ledger schema/identity missing'
schema_v13 = json.loads((root / 'app/schemas/com.esmaeil.groceryapp.AppDatabase/13.json').read_text(encoding='utf-8'))['database']
assert schema_v13['version'] == 13 and schema_v13['identityHash'] == '6ca106831973dcbd35da41c1f93c88a2', 'Room v13 historical schema identity changed'
assert 'OutboxEvent.class' in database and 'outboxDao()' in database, 'Room Outbox entity/DAO registration missing'
assert 'MIGRATION_13_14' in database and 'CREATE TABLE IF NOT EXISTS outbox_events' in database, 'Outbox v13-to-v14 additive migration missing'
assert 'database.runInTransaction' in sale_service, 'sales are not posted transactionally'
assert 'import android.database.sqlite.SQLiteOpenHelper' not in java_sources
backup_manager = (java_root / 'com/esmaeil/groceryapp/RoomBackupManager.java').read_text(encoding='utf-8')
assert 'import android.database.sqlite.SQLiteDatabase' not in java_sources.replace(backup_manager, ''), 'Raw SQLite access is restricted to read-only backup-file validation'
assert 'SQLiteDatabase.OPEN_READONLY' in backup_manager and 'validateSourceDatabaseFile' in backup_manager, 'Backup source validation must remain read-only'
webview_activity = (java_root / 'com/esmaeil/groceryapp/WebViewAccountingActivity.java').read_text(encoding='utf-8')
assert 'WebViewAssetLoader' in webview_activity, 'WebView must serve bundled assets through WebViewAssetLoader'
assert 'setAllowFileAccess(false)' in webview_activity, 'WebView file access must remain disabled'
assert 'setAllowContentAccess(false)' in webview_activity, 'WebView content access must remain disabled'
assert 'MIXED_CONTENT_NEVER_ALLOW' in webview_activity, 'WebView mixed content must remain disabled'
assert 'addJavascriptInterface' in webview_activity and 'AccountingWebViewBridge' in webview_activity, 'restricted accounting bridge missing'
assert 'appassets.androidplatform.net' in webview_activity, 'trusted local asset origin missing'
room_test = (root / 'app/src/test/java/com/esmaeil/groceryapp/RoomPersistenceTest.java')
assert room_test.is_file(), 'Room persistence tests missing'
room_test_source = room_test.read_text(encoding='utf-8')
assert 'migrationTwelveToThirteenAddsNullableShiftLinksAndPreservesHistoricalRows' in room_test_source, 'Room 12-to-13 migration coverage missing'
assert 'migrationThirteenToFourteenAddsOutboxWithoutChangingHistoricalRows' in room_test_source, 'Room 13-to-14 Outbox migration coverage missing'
assert 'inventoryAndPartnersSurviveDatabaseCloseAndReopen' in room_test_source
assert 'migrationFromVersionFourPreservesInventoryAndJournalData' in room_test_source
for test_name in ('migrationFromVersionSixAddsLogicalDeleteWithoutChangingExistingRows',
                  'cashAndCreditSalesPostInvoiceStockMovementAndBalancedJournal',
                  'failedStockUpdateRollsBackInvoiceJournalAndMovements',
                  'legacyBackupImportIsCountedAndIdempotent',
                  'migrationsThroughVersionElevenPreserveUserStockAndAddBarcodeHistory',
                  'ownerPinIsDerivedAndRecoveryCodeRotatesAfterUse',
                  'managerIsBlockedFromOwnerOnlyBackupOperations',
                  'saleReturnRestocksOnceRefundsCashAndRejectsExcessQuantity',
                  'purchaseReturnReducesStockAndSupplierBalanceWithBalancedJournal',
                  'purchasePaymentsAndCreditReceiptsUpdateBalancesExactlyOnce',
                  'operatingExpensesAndOwnerWithdrawalsRemainDistinct',
                  'multiItemPartialSaleUpdatesEachStockCashCustomerAndJournalOnce',
                  'openingBalancesAndNewItemsPostBalancedEntriesAndSettleNormally',
                  'supplierCreditPurchaseDoesNotRequireOpeningCash'):
    assert test_name in room_test_source, f'{test_name} test missing'

ids = re.findall(r'\bid=["\']([^"\']+)["\']', s)
dupes = sorted({x for x in ids if ids.count(x) > 1})
if dupes: print('Duplicate HTML ids:', dupes); sys.exit(2)
assert (root / 'app/src/main/AndroidManifest.xml').is_file()
assert (root / '.github/workflows/build-apk.yml').is_file()
manifest = (root / 'app/src/main/AndroidManifest.xml').read_text(encoding='utf-8')
about = root / 'app/src/main/res/layout/activity_about.xml'
main_layout = (root / 'app/src/main/res/layout/activity_main.xml').read_text(encoding='utf-8')
identity = (root / 'app/src/main/java/com/esmaeil/groceryapp/AppIdentity.java').read_text(encoding='utf-8')
about_activity = (root / 'app/src/main/java/com/esmaeil/groceryapp/AboutActivity.java').read_text(encoding='utf-8')
assert 'android:label="محاسبة بقالتي"' in manifest, 'official Android app label missing'
assert about.is_file(), 'About screen layout missing'
about_layout = about.read_text(encoding='utf-8')
for view_id in ('tvAboutAppName', 'tvAboutOwner', 'tvAboutVersion',
                'tvAboutReleaseDate', 'tvAboutCopyright', 'tvAboutContact'):
    assert f'@+id/{view_id}' in about_layout, f'{view_id} missing from About screen'
assert '© 2026 إسماعيل أبكر. جميع الحقوق محفوظة.' in identity
for identity_field in ('APP_NAME', 'OWNER', 'DESCRIPTION', 'RELEASE_DATE', 'COPYRIGHT'):
    assert f'AppIdentity.{identity_field}' in about_activity, f'{identity_field} not shown in About activity'
assert 'BuildConfig.VERSION_NAME' in about_activity, 'build version is not shown in About activity'
assert 'إسماعيل أبكر' not in main_layout, 'owner identity must not occupy the main screen'
assert 'CONTACT_EMAIL = ""' in identity, 'official email must remain unset until provided by owner'
print('PASS: index.html exists')
print('PASS: app label/source marker present')
print('PASS: legacy HTML backup remains separate from the native Room runtime')
print('PASS: Android runtime uses Room without independent SQLite/WebView storage')
print('PASS: Room restart and version-4 migration tests are present')
print('PASS: Room v11 additive migration chain, transactional sale/returns, rollback, and legacy import tests are present')
print(f'PASS: {len(ids)} HTML IDs, no duplicates')
print('PASS: Arabic app identity, separate About screen, and unset contact email')
print('NOTE: This is a source preflight only; it does not compile Android or validate runtime behavior.')
