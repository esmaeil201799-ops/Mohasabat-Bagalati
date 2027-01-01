package com.esmaeil.groceryapp;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Posting correction boundary.
 *
 * EXECUTION SCOPE IS INTENTIONALLY LIMITED to posted SALE_RETURN and
 * PURCHASE_RETURN invoices through reverseReturn(). Ordinary SALE_CASH,
 * SALE_CREDIT and PURCHASE invoices, payments/receipts/settlements, and
 * partner opening balances or balances are explicitly unsupported and must
 * remain blocked. Do not add a generic reversal entry point.
 *
 * Any future document type requires a dedicated dependency-reversal service,
 * authorization checks, atomic audit linkage, idempotency protection, and
 * balance/inventory/reconciliation tests before it can be enabled.
 */
public final class PostingCorrectionService {
    private final AppDatabase database;

    public PostingCorrectionService(AppDatabase database) {
        if (database == null) throw new IllegalArgumentException("قاعدة البيانات مطلوبة");
        this.database = database;
    }

    public List<PostingCorrectionCandidate> search(String query) {
        SessionManager.require(database,
                SessionManager.Permission.REVIEW_POSTING_CORRECTIONS);
        String normalized = query == null ? "" : query.trim();
        if (normalized.length() > 120) {
            throw new IllegalArgumentException("عبارة البحث طويلة جداً");
        }
        List<PostingCorrectionCandidate> candidates =
                database.erpDao().searchPostingCorrectionCandidates(normalized);
        return candidates == null ? Collections.emptyList() : candidates;
    }

    /**
     * The only correction currently executable through this service is a posted
     * return invoice. Ordinary sales, purchases, partner balances and payments stay
     * blocked until their complete dependency reversal has dedicated tests.
     */
    public Invoice reverseReturn(String originalReturnInvoiceId, String reason,
                                 String idempotencyKey) {
        AppUser actor = SessionManager.require(database,
                SessionManager.Permission.EXECUTE_POSTING_CORRECTIONS);
        String normalizedReason = reason == null ? "" : reason.trim();
        String normalizedKey = idempotencyKey == null ? "" : idempotencyKey.trim();
        if (originalReturnInvoiceId == null || originalReturnInvoiceId.trim().isEmpty()
                || normalizedReason.isEmpty() || normalizedReason.length() > 500
                || normalizedKey.isEmpty() || normalizedKey.length() > 120) {
            throw new IllegalArgumentException("المستند والسبب ومفتاح منع التكرار مطلوبة وبحدود صحيحة");
        }

        Invoice[] result = new Invoice[1];
        database.runInTransaction(() -> {
            PostingCorrectionRecord byKey = database.postingCorrectionDao()
                    .findByIdempotencyKey(normalizedKey);
            if (byKey != null) {
                if (!"INVOICE".equals(byKey.originalDocumentType)
                        || !originalReturnInvoiceId.equals(byKey.originalDocumentId)
                        || !normalizedReason.equals(byKey.reason)
                        || !PostingCorrectionRecord.STATUS_REVERSED.equals(byKey.status)) {
                    throw new IllegalStateException("مفتاح التصحيح مستخدم لطلب مختلف أو غير مكتمل");
                }
                Invoice existing = database.erpDao().getInvoice(byKey.reversalDocumentId);
                if (existing == null || !"POSTED".equals(existing.status)) {
                    throw new IllegalStateException("سجل التصحيح موجود لكن مستند العكس غير مكتمل");
                }
                result[0] = existing;
                return;
            }

            PostingCorrectionRecord existingForOriginal = database.postingCorrectionDao()
                    .findByOriginal("INVOICE", originalReturnInvoiceId);
            if (existingForOriginal != null) {
                throw new IllegalStateException("يوجد تصحيح مسجل لهذا المستند؛ يمنع العكس المزدوج");
            }

            Invoice original = database.erpDao().getInvoice(originalReturnInvoiceId);
            if (original == null || !"POSTED".equals(original.status)
                    || (!"SALE_RETURN".equals(original.type)
                    && !"PURCHASE_RETURN".equals(original.type))) {
                throw new IllegalStateException(
                        "التنفيذ الآمن متاح حالياً لمرتجعات البيع والشراء المرحلة فقط؛ بقية المستندات مقفلة");
            }

            String reversalKey = "posting-correction:" + normalizedKey;
            Invoice reversal = new ReturnReversalService(database).reverse(
                    originalReturnInvoiceId, normalizedReason, reversalKey);

            long now = System.currentTimeMillis();
            PostingCorrectionRecord record = new PostingCorrectionRecord();
            record.correctionId = UUID.randomUUID().toString();
            record.originalDocumentType = "INVOICE";
            record.originalDocumentId = originalReturnInvoiceId;
            record.reversalDocumentType = "INVOICE";
            record.reversalDocumentId = reversal.invoiceId;
            record.idempotencyKey = normalizedKey;
            record.reason = normalizedReason;
            record.actorUserId = actor.userId;
            record.status = PostingCorrectionRecord.STATUS_REVERSED;
            record.createdAt = now;
            record.completedAt = now;
            database.postingCorrectionDao().insert(record);

            AccountingAccounts.audit(database, actor.userId, "POSTING_CORRECTION",
                    "INVOICE", originalReturnInvoiceId,
                    "عكس تصحيحي للمرتجع " + originalReturnInvoiceId
                            + " وربطه بالمستند العكسي " + reversal.invoiceId
                            + " — السبب: " + normalizedReason, now);
            result[0] = reversal;
        });
        return result[0];
    }
}
