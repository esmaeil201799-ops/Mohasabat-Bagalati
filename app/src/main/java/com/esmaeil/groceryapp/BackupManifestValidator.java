package com.esmaeil.groceryapp;

import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Strict, authenticated backup manifest contract for the supported Room v14 database. */
final class BackupManifestValidator {
    static final int FORMAT_VERSION = 1;
    static final String ROOM_V14_IDENTITY_HASH = "d271224f312d7616b878c3fbc6b31272";
    private static final Set<String> TABLES = new HashSet<>(Arrays.asList(
            "accounts",
            "journal_entries",
            "journal_lines",
            "inventory_items",
            "units",
            "stock_movements",
            "unit_conversions",
            "business_partners",
            "invoices",
            "invoice_lines",
            "payments",
            "cash_boxes",
            "cash_movements",
            "expenses",
            "owner_withdrawals",
            "app_users",
            "audit_events",
            "app_settings",
            "work_shifts",
            "legacy_archive",
            "item_barcodes",
            "return_reversals",
            "outbox_events"
    ));

    private BackupManifestValidator() { }

    static void validate(JSONObject metadata) throws IOException, JSONException {
        if (metadata == null || metadata.getInt("formatVersion") != FORMAT_VERSION) {
            throw new IOException("صيغة بيان النسخة غير مدعومة");
        }
        if (!BuildConfig.APPLICATION_ID.equals(metadata.getString("applicationId"))) {
            throw new IOException("النسخة الاحتياطية لا تخص هذا التطبيق");
        }
        if (metadata.getInt("databaseVersion") != AppDatabase.SCHEMA_VERSION
                || !ROOM_V14_IDENTITY_HASH.equals(metadata.getString("databaseIdentityHash"))) {
            throw new IOException("هوية مخطط قاعدة البيانات غير متوافقة");
        }
        if (metadata.getLong("createdAt") <= 0
                || metadata.getString("createdAtUtc").trim().isEmpty()
                || metadata.getString("appVersion").trim().isEmpty()) {
            throw new IOException("بيانات إصدار أو تاريخ النسخة غير صالحة");
        }
        long debit = metadata.getLong("journalDebitTotal");
        long credit = metadata.getLong("journalCreditTotal");
        if (debit < 0 || credit < 0 || debit != credit) {
            throw new IOException("إجماليات القيود في بيان النسخة غير متوازنة");
        }
        JSONObject counts = metadata.getJSONObject("tableCounts");
        Set<String> names = new HashSet<>();
        for (java.util.Iterator<String> iterator = counts.keys(); iterator.hasNext();) {
            names.add(iterator.next());
        }
        if (!TABLES.equals(names)) {
            throw new IOException("قائمة جداول النسخة لا تطابق مخطط Room v14");
        }
        for (String table : TABLES) {
            if (counts.getLong(table) < 0) {
                throw new IOException("عدد سجلات جدول النسخة غير صالح: " + table);
            }
        }
    }
}
