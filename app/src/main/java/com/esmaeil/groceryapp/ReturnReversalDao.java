package com.esmaeil.groceryapp;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

@Dao
public interface ReturnReversalDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insert(ReturnReversal reversal);

    @Query("SELECT * FROM return_reversals WHERE originalReturnInvoiceId = :invoiceId LIMIT 1")
    ReturnReversal findByOriginalReturnInvoiceId(String invoiceId);

    @Query("SELECT * FROM return_reversals WHERE idempotencyKey = :idempotencyKey LIMIT 1")
    ReturnReversal findByIdempotencyKey(String idempotencyKey);
}
