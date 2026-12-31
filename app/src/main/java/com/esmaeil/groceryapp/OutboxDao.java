package com.esmaeil.groceryapp;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import java.util.List;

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

    @Query("SELECT * FROM outbox_events e "
            + "WHERE e.tenantId = :tenantId AND e.state IN ('PENDING','RETRY') "
            + "AND (e.nextAttemptAt IS NULL OR e.nextAttemptAt <= :now) "
            + "AND NOT EXISTS (SELECT 1 FROM outbox_events prior "
            + "WHERE prior.tenantId = e.tenantId "
            + "AND prior.aggregateType = e.aggregateType "
            + "AND prior.aggregateId = e.aggregateId "
            + "AND prior.sequence < e.sequence AND prior.state != 'SENT') "
            + "ORDER BY e.createdAt, e.aggregateType, e.aggregateId, e.sequence "
            + "LIMIT :limit")
    List<OutboxEvent> findDeliverable(String tenantId, long now, int limit);

    @Query("UPDATE outbox_events SET state = 'SENT', attemptCount = attemptCount + 1, "
            + "acknowledgedAt = :acknowledgedAt, serverVersion = :serverVersion, "
            + "serverReceipt = :serverReceipt, nextAttemptAt = NULL, lastErrorCode = NULL "
            + "WHERE eventId = :eventId AND state IN ('PENDING','RETRY')")
    int markSent(String eventId, long acknowledgedAt, Long serverVersion, String serverReceipt);

    @Query("UPDATE outbox_events SET state = 'RETRY', attemptCount = attemptCount + 1, "
            + "nextAttemptAt = :nextAttemptAt, lastErrorCode = :errorCode "
            + "WHERE eventId = :eventId AND state IN ('PENDING','RETRY')")
    int markRetry(String eventId, long nextAttemptAt, String errorCode);

    @Query("UPDATE outbox_events SET state = 'FAILED', attemptCount = attemptCount + 1, "
            + "nextAttemptAt = NULL, lastErrorCode = :errorCode "
            + "WHERE eventId = :eventId AND state IN ('PENDING','RETRY')")
    int markFailed(String eventId, String errorCode);

    @Query("SELECT MIN(nextAttemptAt) FROM outbox_events WHERE tenantId = :tenantId "
            + "AND state IN ('PENDING','RETRY') AND nextAttemptAt IS NOT NULL")
    Long earliestScheduledAttempt(String tenantId);

    @Query("SELECT COUNT(*) FROM outbox_events")
    int count();
}
