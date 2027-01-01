package com.esmaeil.groceryapp;

import java.util.Collections;
import java.util.List;

/**
 * Read-only discovery for posted documents that may need correction.
 * This service intentionally does not reverse or mutate accounting data.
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
}
