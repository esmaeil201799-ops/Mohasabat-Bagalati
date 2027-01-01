package com.esmaeil.groceryapp;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

@Dao
public interface PostingCorrectionDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insert(PostingCorrectionRecord record);

    @Query("SELECT * FROM posting_corrections WHERE originalDocumentType = :type AND originalDocumentId = :id LIMIT 1")
    PostingCorrectionRecord findByOriginal(String type, String id);

    @Query("SELECT * FROM posting_corrections WHERE idempotencyKey = :key LIMIT 1")
    PostingCorrectionRecord findByIdempotencyKey(String key);

    @Query("SELECT COUNT(*) FROM posting_corrections WHERE originalDocumentType = :type AND originalDocumentId = :id")
    int countForOriginal(String type, String id);
}
