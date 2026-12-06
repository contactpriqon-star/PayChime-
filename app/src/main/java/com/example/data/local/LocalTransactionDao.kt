package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface LocalTransactionDao {

    @Query(
        "SELECT * FROM offline_transactions " +
            "WHERE syncStatus != 'SYNCED' " +
            "ORDER BY capturedAtMs DESC"
    )
    fun observePendingTransactions(): Flow<List<LocalTransactionEntity>>

    @Query("SELECT * FROM offline_transactions ORDER BY capturedAtMs DESC LIMIT 500")
    fun observeAllLocalTransactions(): Flow<List<LocalTransactionEntity>>

    @Query("SELECT COUNT(*) FROM offline_transactions WHERE syncStatus != 'SYNCED'")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM offline_transactions")
    fun observeTotalCachedCount(): Flow<Int>

    @Query(
        "SELECT * FROM offline_transactions " +
            "WHERE capturedAtMs BETWEEN :startMs AND :endMs " +
            "AND (:outletId IS NULL OR outletId = :outletId) " +
            "AND txStatus != 'REFUNDED' " +
            "ORDER BY capturedAtMs DESC"
    )
    fun observeFilteredTransactions(
        startMs: Long,
        endMs: Long,
        outletId: String?,
    ): Flow<List<LocalTransactionEntity>>

    @Query(
        "SELECT * FROM offline_transactions " +
            "WHERE capturedAtMs BETWEEN :startMs AND :endMs " +
            "AND txStatus != 'REFUNDED' " +
            "ORDER BY capturedAtMs DESC"
    )
    fun observeTransactionsInDateRange(
        startMs: Long,
        endMs: Long,
    ): Flow<List<LocalTransactionEntity>>

    @Query(
        "SELECT * FROM offline_transactions " +
            "WHERE capturedAtMs BETWEEN :startMs AND :endMs " +
            "AND txStatus != 'REFUNDED' " +
            "ORDER BY capturedAtMs DESC"
    )
    suspend fun getTransactionsInRangeSnapshot(
        startMs: Long,
        endMs: Long,
    ): List<LocalTransactionEntity>

    @Query(
        "SELECT * FROM offline_transactions " +
            "WHERE syncStatus != 'SYNCED' " +
            "ORDER BY capturedAtMs ASC"
    )
    suspend fun getPendingTransactionsSnapshot(): List<LocalTransactionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTransaction(entity: LocalTransactionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<LocalTransactionEntity>)

    @Query(
        "UPDATE offline_transactions " +
            "SET syncStatus = 'SYNCED', firestoreDocId = :firestoreDocId, lastSyncError = NULL " +
            "WHERE localId = :localId"
    )
    suspend fun markSynced(localId: String, firestoreDocId: String)

    @Query(
        "UPDATE offline_transactions " +
            "SET syncStatus = 'FAILED', retryCount = retryCount + 1, lastSyncError = :errorMessage " +
            "WHERE localId = :localId"
    )
    suspend fun markSyncFailed(localId: String, errorMessage: String)

    @Query("DELETE FROM offline_transactions WHERE localId = :localId")
    suspend fun deleteByLocalId(localId: String)

    @Query("DELETE FROM offline_transactions WHERE firestoreDocId = :docId AND localId != :keepLocalId")
    suspend fun deleteDuplicateSyncedForDoc(docId: String, keepLocalId: String)

    @Query("DELETE FROM offline_transactions WHERE syncStatus = 'SYNCED' AND capturedAtMs < :cutoffMs")
    suspend fun pruneSyncedOlderThan(cutoffMs: Long)

    @Query("DELETE FROM offline_transactions WHERE syncStatus = 'SYNCED'")
    suspend fun clearAllSyncedMirrorRows()

    @Query("DELETE FROM offline_transactions WHERE syncStatus = 'SYNCED' AND firestoreDocId NOT IN (:activeDocIds)")
    suspend fun deleteSyncedNotIn(activeDocIds: List<String>)
}
