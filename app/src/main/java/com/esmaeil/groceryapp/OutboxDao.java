package com.esmaeil.groceryapp;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

@Dao
public interface OutboxDao {
    @Query("SELECT * FROM outbox_events WHERE tenantId = :tenantId "
            + "AND idempotencyKey = :idempotencyKey LIMIT 1")
    OutboxEvent findByTenantAndIdempotencyKey(String tenantId, String idempotencyKey);

    @Query("SELECT COALESCE(MAX(sequence), 0) + 1 FROM outbox_events "
            + "WHERE tenantId = :tenantId AND aggregateType = :aggregateType "
            + "AND aggregateId = :aggregateId")
    long nextSequence(String tenantId, String aggregateType, String aggregateId);

    @Insert(onConflict = OnConflictStrategy.ABORT)
    void insert(OutboxEvent event);

    @Query("SELECT COUNT(*) FROM outbox_events")
    int count();
}
