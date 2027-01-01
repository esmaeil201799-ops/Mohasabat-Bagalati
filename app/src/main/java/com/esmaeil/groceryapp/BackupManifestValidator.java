package com.esmaeil.groceryapp;

import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Authenticated backup manifest contract for Room v14 legacy and Room v15 current databases. */
final class BackupManifestValidator {
    static final int FORMAT_VERSION = 1;
    static final int ROOM_V14_VERSION = 14;
    static final String ROOM_V14_IDENTITY_HASH = "d271224f312d7616b878c3fbc6b31272";
    static final String ROOM_V15_IDENTITY_HASH = "b86785618709c5e8bf33e7afce28775b";
    private static final Set<String> V14_TABLES = new HashSet<>(Arrays.asList(
            "accounts", "journal_entries", "journal_lines", "inventory_items", "units",
            "stock_movements", "unit_conversions", "business_partners", "invoices",
            "invoice_lines", "payments", "cash_boxes", "cash_movements", "expenses",
            "owner_withdrawals", "app_users", "audit_events", "app_settings", "work_shifts",
            "legacy_archive", "item_barcodes", "return_reversals", "outbox_events"));
    private static final Set<String> V15_TABLES = new HashSet<>(V14_TABLES);
    static { V15_TABLES.add("posting_corrections"); }

    private BackupManifestValidator() { }

    static void validate(JSONObject metadata) throws IOException, JSONException {
        if (metadata == null || metadata.getInt("formatVersion") != FORMAT_VERSION)
            throw new IOException("صيغة بيان النسخة غير مدعومة");
        if (!BuildConfig.APPLICATION_ID.equals(metadata.getString("applicationId")))
            throw new IOException("النسخة الاحتياطية لا تخص هذا التطبيق");

        int version = metadata.getInt("databaseVersion");
        String identity = metadata.getString("databaseIdentityHash");
        Set<String> expectedTables;
        if (version == ROOM_V14_VERSION) {
            expectedTables = V14_TABLES;
            if (!ROOM_V14_IDENTITY_HASH.equals(identity))
                throw new IOException("هوية مخطط Room v14 غير متوافقة");
        } else if (version == AppDatabase.SCHEMA_VERSION) {
            expectedTables = V15_TABLES;
            if (!ROOM_V15_IDENTITY_HASH.equals(identity))
                throw new IOException("هوية مخطط Room v15 لا تطابق المخطط المولّد والمعتمد");
        } else {
            throw new IOException("إصدار قاعدة النسخة غير مدعوم");
        }
        if (metadata.getLong("createdAt") <= 0
                || metadata.getString("createdAtUtc").trim().isEmpty()
                || metadata.getString("appVersion").trim().isEmpty())
            throw new IOException("بيانات إصدار أو تاريخ النسخة غير صالحة");

        long debit = metadata.getLong("journalDebitTotal");
        long credit = metadata.getLong("journalCreditTotal");
        if (debit < 0 || credit < 0 || debit != credit)
            throw new IOException("إجماليات القيود في بيان النسخة غير متوازنة");

        JSONObject counts = metadata.getJSONObject("tableCounts");
        Set<String> names = new HashSet<>();
        for (java.util.Iterator<String> it = counts.keys(); it.hasNext();) names.add(it.next());
        if (!expectedTables.equals(names))
            throw new IOException("قائمة جداول النسخة لا تطابق مخطط Room v" + version);
        for (String table : expectedTables) {
            if (counts.getLong(table) < 0)
                throw new IOException("عدد سجلات جدول النسخة غير صالح: " + table);
        }
    }
}
